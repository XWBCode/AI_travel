package com.aitravel.modules.account.service;

import com.aitravel.common.api.ErrorCode;
import com.aitravel.common.exception.BizException;
import com.aitravel.common.web.CurrentUser;
import com.aitravel.modules.account.dto.ExportTicketVO;
import com.aitravel.modules.account.entity.AccountExportRequest;
import com.aitravel.modules.account.entity.PrivacyAuditLog;
import com.aitravel.modules.account.mapper.AccountExportRequestMapper;
import com.aitravel.modules.user.entity.User;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 数据导出（S4-1）：二次验证、同步生成 JSON+Markdown ZIP、一次性 24h 下载链接。
 *
 * <p>只导出本人数据；严格排除 password_hash / token / 内部规则证据 / 他人信息 / 密钥。
 */
@Slf4j
@Service
public class AccountExportService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;
    private final AccountExportRequestMapper exportMapper;
    private final ObjectMapper objectMapper;
    private final PrivacyAuditService auditService;
    private final Path exportDir;
    private final long ttlHours;

    public AccountExportService(JdbcTemplate jdbc, PasswordEncoder passwordEncoder,
                                AccountExportRequestMapper exportMapper, ObjectMapper objectMapper,
                                PrivacyAuditService auditService,
                                @Value("${app.privacy.export-dir:../data/exports}") String exportDir,
                                @Value("${app.privacy.export-ttl-hours:24}") long ttlHours) {
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
        this.exportMapper = exportMapper;
        this.objectMapper = objectMapper;
        this.auditService = auditService;
        this.exportDir = Path.of(exportDir).toAbsolutePath().normalize();
        this.ttlHours = ttlHours;
    }

    @Transactional(rollbackFor = Exception.class)
    public ExportTicketVO requestExport(String password) {
        User user = CurrentUser.requireUser();
        if (password == null || !passwordEncoder.matches(password, user.getPasswordHash())) {
            auditFailure(user.getId(), user.getId(), "EXPORT_REQUEST", "reason=REAUTH_FAILED");
            throw new BizException(ErrorCode.REAUTH_FAILED);
        }
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime expiresAt = now.plusHours(ttlHours);
        byte[] zip = buildZip(user.getId(), now);
        String token = randomToken();
        String tokenHash = sha256Hex(token);
        String fileName = "ai-travel-export-" + user.getId() + "-" + FILE_TS.format(now) + "-"
                + UUID.randomUUID().toString().substring(0, 8) + ".zip";
        Path filePath = exportDir.resolve(fileName).normalize();
        if (!filePath.startsWith(exportDir)) {
            throw new IllegalStateException("export path invalid");
        }
        try {
            Files.createDirectories(exportDir);
            Files.write(filePath, zip);
        } catch (Exception e) {
            throw new IllegalStateException("export file write failed", e);
        }
        AccountExportRequest request = new AccountExportRequest();
        request.setUserId(user.getId());
        request.setTokenHash(tokenHash);
        request.setFilePath(filePath.toString());
        request.setFileSize((long) zip.length);
        request.setExpiresAt(expiresAt);
        request.setCreateTime(now);
        try {
            exportMapper.insert(request);
        } catch (RuntimeException e) {
            try {
                Files.deleteIfExists(filePath);
            } catch (Exception ignored) {
                // 清理失败不影响抛出原始异常
            }
            throw e;
        }
        auditService.append(user.getId(), user.getId(), PrivacyAuditLog.EXPORT_REQUEST,
                "exportId=" + request.getId() + "; size=" + zip.length + "; expiresAt=" + expiresAt);
        ExportTicketVO vo = new ExportTicketVO();
        vo.setFileName(fileName);
        vo.setSize(zip.length);
        vo.setExpiresAt(expiresAt);
        vo.setDownloadUrl("/api/account/export/download?token=" + token);
        log.info("数据导出已生成 userId={} exportId={} size={}", user.getId(), request.getId(), zip.length);
        return vo;
    }

    /** 一次性下载：持有高熵 token 即可（白名单路由），库中只存哈希；下载即作废并删除文件。 */
    @Transactional(rollbackFor = Exception.class)
    public ExportDownload download(String token) {
        if (token == null || token.isBlank()) {
            throw new BizException(ErrorCode.EXPORT_LINK_INVALID);
        }
        AccountExportRequest request = exportMapper.lockByTokenHash(sha256Hex(token.trim()));
        // 未匹配到导出记录的随机/伪造 token 不落库审计，避免匿名端点被无效探测写放大；
        // 已签发但已用/过期/文件缺失的失败尝试按数据主体记 FAIL 审计。
        if (request == null) {
            throw new BizException(ErrorCode.EXPORT_LINK_INVALID);
        }
        LocalDateTime now = LocalDateTime.now();
        if (request.getUsedAt() != null
                || request.getExpiresAt() == null || !now.isBefore(request.getExpiresAt())) {
            auditFailure(request.getUserId(), 0L, "EXPORT_DOWNLOAD", "reason=USED_OR_EXPIRED");
            throw new BizException(ErrorCode.EXPORT_LINK_INVALID);
        }
        Path filePath = Path.of(request.getFilePath());
        byte[] content;
        try {
            if (!Files.exists(filePath)) {
                auditFailure(request.getUserId(), 0L, "EXPORT_DOWNLOAD", "reason=FILE_MISSING");
                throw new BizException(ErrorCode.EXPORT_LINK_INVALID);
            }
            content = Files.readAllBytes(filePath);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            auditFailure(request.getUserId(), 0L, "EXPORT_DOWNLOAD", "reason=FILE_READ_FAILED");
            throw new BizException(ErrorCode.EXPORT_LINK_INVALID);
        }
        int updated = jdbc.update("UPDATE t_account_export_request SET used_at=? WHERE id=? AND used_at IS NULL",
                now, request.getId());
        if (updated != 1) {
            auditFailure(request.getUserId(), 0L, "EXPORT_DOWNLOAD", "reason=CONCURRENT_OR_USED");
            throw new BizException(ErrorCode.EXPORT_LINK_INVALID);
        }
        try {
            Files.deleteIfExists(filePath);
        } catch (Exception e) {
            log.warn("下载后删除导出文件失败 exportId={} err={}", request.getId(), e.getClass().getSimpleName());
        }
        auditService.append(request.getUserId(), request.getUserId(), PrivacyAuditLog.EXPORT_DOWNLOAD,
                "exportId=" + request.getId() + "; size=" + content.length);
        return new ExportDownload(filePath.getFileName().toString(), content);
    }

    /** 清理过期导出记录与文件（已使用记录一并清理；下载接口已先判定 used_at/expires_at）。 */
    @Scheduled(fixedDelayString = "${app.privacy.export-sweep-ms:600000}",
            initialDelayString = "${app.privacy.export-initial-delay-ms:30000}")
    public void cleanupExpired() {
        try {
            List<Map<String, Object>> expired = jdbc.queryForList(
                    "SELECT id, file_path FROM t_account_export_request WHERE expires_at < ?", LocalDateTime.now());
            for (Map<String, Object> row : expired) {
                try {
                    Files.deleteIfExists(Path.of(String.valueOf(row.get("file_path"))));
                } catch (Exception ignored) {
                    // 文件不存在/已被下载时忽略
                }
                jdbc.update("DELETE FROM t_account_export_request WHERE id=?", row.get("id"));
            }
        } catch (RuntimeException e) {
            log.warn("清理过期导出失败 err={}", e.getClass().getSimpleName());
        }
    }

    private byte[] buildZip(Long userId, LocalDateTime generatedAt) {
        try {
            Map<String, byte[]> files = new LinkedHashMap<>();
            files.put("account.json", jsonBytes(rows(
                    "SELECT id, username, nickname, avatar_url, bio, role, status, create_time, update_time " +
                            "FROM t_user WHERE id=?", userId)));
            String planIds = "(SELECT id FROM t_travel_plan WHERE user_id=? AND deleted=0)";
            Map<String, Object> plans = new LinkedHashMap<>();
            plans.put("plans", rows("SELECT * FROM t_travel_plan WHERE user_id=? AND deleted=0 ORDER BY id", userId));
            plans.put("days", rows("SELECT * FROM t_travel_day WHERE plan_id IN " + planIds +
                    " AND deleted=0 ORDER BY id", userId));
            plans.put("items", rows("SELECT * FROM t_travel_item WHERE day_id IN (SELECT id FROM t_travel_day " +
                    "WHERE plan_id IN " + planIds + " AND deleted=0) AND deleted=0 ORDER BY id", userId));
            plans.put("budgetItems", rows("SELECT * FROM t_budget_item WHERE plan_id IN " + planIds +
                    " AND deleted=0 ORDER BY id", userId));
            plans.put("accommodations", rows("SELECT * FROM t_accommodation WHERE plan_id IN " + planIds +
                    " AND deleted=0 ORDER BY id", userId));
            plans.put("transportSegments", rows("SELECT * FROM t_transport_segment WHERE plan_id IN " + planIds +
                    " AND deleted=0 ORDER BY id", userId));
            plans.put("versions", rows("SELECT * FROM t_plan_version WHERE plan_id IN " + planIds +
                    " AND deleted=0 ORDER BY id", userId));
            plans.put("progress", rows("SELECT * FROM t_travel_progress WHERE plan_id IN " + planIds +
                    " ORDER BY id", userId));
            plans.put("adjustments", rows("SELECT * FROM t_plan_adjustment WHERE plan_id IN " + planIds +
                    " AND deleted=0 ORDER BY id", userId));
            files.put("plans.json", jsonBytes(plans));

            Map<String, Object> chats = new LinkedHashMap<>();
            chats.put("sessions", rows("SELECT id, title, last_message_preview, message_count, create_time, update_time " +
                    "FROM t_chat_session WHERE user_id=? AND deleted=0 ORDER BY id", userId));
            chats.put("messages", rows("SELECT id, session_id, user_id, role, content, status, error_message, model, " +
                    "prompt_tokens, completion_tokens, latency_ms, create_time FROM t_chat_message " +
                    "WHERE user_id=? AND deleted=0 ORDER BY id", userId));
            files.put("chats.json", jsonBytes(chats));

            List<Map<String, Object>> articles = rows(
                    "SELECT id, title, summary, content, category, destination, days, tags, ai_generated, status, " +
                            "reject_reason, view_count, like_count, favorite_count, comment_count, submitted_at, " +
                            "reviewed_at, published_at, create_time, update_time " +
                            "FROM t_community_article WHERE user_id=? ORDER BY id", userId);
            Map<String, Object> community = new LinkedHashMap<>();
            community.put("articles", articles);
            community.put("comments", rows("SELECT id, article_id, content, status, reject_reason, reviewed_at, " +
                    "create_time, update_time FROM t_community_comment WHERE user_id=? ORDER BY id", userId));
            community.put("likes", rows("SELECT article_id, create_time FROM t_community_like WHERE user_id=? ORDER BY id", userId));
            community.put("favorites", rows("SELECT article_id, create_time FROM t_community_favorite WHERE user_id=? ORDER BY id", userId));
            community.put("reports", rows("SELECT id, target_type, target_id, article_id, reason_code, detail, risk_level, " +
                    "status, decision, resolution, handled_at, create_time, update_time " +
                    "FROM t_community_report WHERE reporter_id=? ORDER BY id", userId));
            community.put("appeals", rows("SELECT id, action_id, article_id, target_type, target_id, reason, status, " +
                    "review_note, reviewed_at, create_time, update_time FROM t_community_appeal " +
                    "WHERE appellant_id=? ORDER BY id", userId));
            community.put("moderationActions", rows("SELECT id, action_type, target_type, target_id, article_id, reason, " +
                    "before_status, after_status, origin, create_time FROM t_moderation_action " +
                    "WHERE target_user_id=? ORDER BY id", userId));
            files.put("community.json", jsonBytes(community));
            files.put("notifications.json", jsonBytes(rows("SELECT id, type, title, body, plan_id, ref_id, link, read_at, " +
                    "create_time FROM t_notification WHERE user_id=? AND deleted=0 ORDER BY id", userId)));

            for (Map<String, Object> article : articles) {
                String id = String.valueOf(article.get("id"));
                StringBuilder md = new StringBuilder();
                md.append("# ").append(article.get("title")).append("\n\n");
                md.append("- 文章 ID：").append(id).append("\n");
                md.append("- 状态：").append(article.get("status")).append("\n");
                md.append("- 分类：").append(article.get("category")).append("\n");
                md.append("- 目的地：").append(article.get("destination")).append("\n");
                md.append("- 发布日期：").append(article.get("published_at")).append("\n\n");
                md.append("## 摘要\n\n").append(article.get("summary")).append("\n\n");
                md.append("## 正文\n\n").append(article.get("content"));
                files.put("articles/" + id + ".md", md.toString().getBytes(StandardCharsets.UTF_8));
            }
            StringBuilder readme = new StringBuilder();
            readme.append("AI 旅行助手 · 个人数据导出\n");
            readme.append("生成时间（服务器本地时间）：").append(generatedAt).append("\n");
            readme.append("导出用户 ID：").append(userId).append("\n\n");
            readme.append("文件说明：\n");
            readme.append("- account.json：账号基础资料（不含密码哈希、token）；\n");
            readme.append("- plans.json：本人旅行计划、天/行程项、预算、住宿、交通、版本、进度、调整建议；\n");
            readme.append("- chats.json：本人聊天会话与消息；\n");
            readme.append("- community.json：本人文章、评论、点赞、收藏、本人提交的举报、本人申诉、涉及本人内容的处置记录；\n");
            readme.append("- notifications.json：本人站内通知；\n");
            readme.append("- articles/<文章ID>.md：本人文章的 Markdown 原文与元信息。\n\n");
            readme.append("不包含：密码哈希、登录 token、系统密钥、内部审核规则/命中证据、审核员/举报人身份、");
            readme.append("其他用户的个人资料与评论内容、AI 原始响应日志、删除台账文件。\n");
            readme.append("数据字段以数据库列名（snake_case）输出，时间按服务器本地时间。\n");
            files.put("README.txt", readme.toString().getBytes(StandardCharsets.UTF_8));

            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (ZipOutputStream zos = new ZipOutputStream(bos, StandardCharsets.UTF_8)) {
                for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                    zos.putNextEntry(new ZipEntry(entry.getKey()));
                    zos.write(entry.getValue());
                    zos.closeEntry();
                }
            }
            return bos.toByteArray();
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("export build failed", e);
        }
    }

    private byte[] jsonBytes(Object value) throws Exception {
        return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(value);
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        List<Map<String, Object>> raw = jdbc.queryForList(sql, args);
        List<Map<String, Object>> result = new ArrayList<>(raw.size());
        for (Map<String, Object> row : raw) {
            Map<String, Object> clean = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : row.entrySet()) {
                Object value = entry.getValue();
                if (value instanceof Timestamp ts) {
                    value = ts.toLocalDateTime().toString();
                } else if (value instanceof java.sql.Date date) {
                    value = date.toString();
                } else if (value instanceof byte[] bytes) {
                    value = Base64.getEncoder().encodeToString(bytes);
                }
                clean.put(entry.getKey(), value);
            }
            result.add(clean);
        }
        return result;
    }

    /** 失败/拒绝尝试写隐私审计；写失败不影响原始业务错误返回。 */
    private void auditFailure(Long userId, Long actorId, String action, String detail) {
        try {
            auditService.appendFailure(userId, actorId, action, detail);
        } catch (RuntimeException e) {
            log.warn("隐私失败审计写入失败 action={} err={}", action, e.getClass().getSimpleName());
        }
    }

    private String randomToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("sha256 failed", e);
        }
    }

    /** 下载结果：文件名 + 字节（返回前文件已删除、used_at 已记录）。 */
    public record ExportDownload(String fileName, byte[] content) {
    }
}
