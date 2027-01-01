package com.aitravel.modules.account.service;

import com.aitravel.common.api.ErrorCode;
import com.aitravel.common.exception.BizException;
import com.aitravel.modules.account.entity.AccountDeletionRequest;
import com.aitravel.modules.account.entity.AccountExportRequest;
import com.aitravel.modules.account.entity.PrivacyAuditLog;
import com.aitravel.modules.account.mapper.AccountDeletionRequestMapper;
import com.aitravel.modules.account.mapper.AccountExportRequestMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * 注销到期清理与备份恢复重放（S4-1）。
 *
 * <p>核心清理动作按 userId 执行，幂等；既不按用户名匹配（避免误删注销后同名新注册的账号），
 * 也不依赖数据库时间/请求状态是否存在（备份恢复后仍可按独立台账重放）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AccountDeletionProcessor {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;
    private final AccountDeletionRequestMapper deletionMapper;
    private final AccountExportRequestMapper exportMapper;
    private final PrivacyAuditService auditService;
    private final DeletionLedgerService ledgerService;
    private final ObjectMapper objectMapper;

    /** 定时任务调用：清理一条到期 PENDING 申请；非 PENDING/未到期返回 null（幂等）。 */
    @Transactional(rollbackFor = Exception.class)
    public PurgeOutcome purgeDueRequest(Long requestId) {
        AccountDeletionRequest request = deletionMapper.lockById(requestId);
        if (request == null || !AccountDeletionRequest.PENDING.equals(request.getStatus())) {
            return null;
        }
        LocalDateTime now = LocalDateTime.now();
        if (request.getExecuteAt() != null && request.getExecuteAt().isAfter(now)) {
            return null;
        }
        PurgeOutcome outcome = doPurge(request.getUserId(), request.getId(), now);
        int retry = request.getRetryCount() == null ? 0 : request.getRetryCount();
        int updated = jdbc.update("UPDATE t_account_deletion_request SET status='COMPLETED', completed_at=?, " +
                        "active_key=NULL, retry_count=?, last_error=NULL, verification_digest=?, update_time=? " +
                        "WHERE id=? AND status='PENDING'",
                now, retry + 1, outcome.digest(), now, request.getId());
        if (updated != 1) {
            throw new BizException(ErrorCode.ACCOUNT_DELETION_ALREADY_PENDING);
        }
        auditService.append(request.getUserId(), 0L, PrivacyAuditLog.DELETE_COMPLETE,
                "requestId=" + request.getId() + "; digest=" + outcome.digest() + "; counts=" + outcome.counts());
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("userId", request.getUserId());
        fields.put("requestId", request.getId());
        fields.put("completedAt", now.toString());
        fields.put("digest", outcome.digest());
        fields.put("retryCount", retry + 1);
        fields.put("counts", outcome.counts());
        ledgerService.append("DELETE_COMPLETE", fields);
        log.info("账号注销清理完成 userId={} requestId={} digest={}", request.getUserId(), request.getId(), outcome.digest());
        return outcome;
    }

    /** 管理员按台账重放：无论请求行/业务行是否被备份恢复，都按 userId 再清一次并记 DELETE_REPLAY。 */
    @Transactional(rollbackFor = Exception.class)
    public PurgeOutcome replayUser(Long userId, Long requestId) {
        LocalDateTime now = LocalDateTime.now();
        PurgeOutcome outcome = doPurge(userId, requestId, now);
        AccountDeletionRequest request = requestId == null ? null : deletionMapper.lockById(requestId);
        if (request == null) {
            request = deletionMapper.lockPendingByUserId(userId);
        }
        if (request != null) {
            int retry = request.getRetryCount() == null ? 0 : request.getRetryCount();
            jdbc.update("UPDATE t_account_deletion_request SET status='COMPLETED', completed_at=?, active_key=NULL, " +
                            "retry_count=?, verification_digest=?, update_time=? WHERE id=?",
                    now, retry + 1, outcome.digest(), now, request.getId());
            requestId = request.getId();
        }
        auditService.append(userId, 0L, PrivacyAuditLog.DELETE_REPLAY,
                "requestId=" + requestId + "; digest=" + outcome.digest());
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("userId", userId);
        fields.put("requestId", requestId);
        fields.put("completedAt", now.toString());
        fields.put("digest", outcome.digest());
        ledgerService.append("DELETE_REPLAY", fields);
        return outcome;
    }

    private PurgeOutcome doPurge(Long userId, Long requestId, LocalDateTime now) {
        Map<String, Long> counts = new LinkedHashMap<>();
        String oldUsername = null;
        List<Map<String, Object>> userRows = jdbc.queryForList(
                "SELECT username FROM t_user WHERE id=? AND deleted=0", userId);
        if (!userRows.isEmpty()) {
            oldUsername = String.valueOf(userRows.get(0).get("username"));
        }

        // 先处理仍可见的已发布评论计数（请求时已隐藏的评论 pending_deletion=1 不再重复扣减）
        List<Map<String, Object>> visibleCommentGroups = jdbc.queryForList(
                "SELECT article_id, COUNT(*) AS c FROM t_community_comment " +
                        "WHERE user_id=? AND status='PUBLISHED' AND deleted=0 AND pending_deletion=0 GROUP BY article_id",
                userId);
        for (Map<String, Object> row : visibleCommentGroups) {
            long c = ((Number) row.get("c")).longValue();
            Object articleId = row.get("article_id");
            jdbc.update("UPDATE t_community_article SET comment_count=GREATEST(comment_count-?,0) WHERE id=?", c, articleId);
        }

        counts.put("appeals", (long) jdbc.update(
                "DELETE FROM t_community_appeal WHERE appellant_id=? OR action_id IN " +
                        "(SELECT id FROM t_moderation_action WHERE target_user_id=? OR article_id IN " +
                        "(SELECT id FROM t_community_article WHERE user_id=?))", userId, userId, userId));
        counts.put("reports", (long) jdbc.update(
                "DELETE FROM t_community_report WHERE reporter_id=? OR target_user_id=? OR article_id IN " +
                        "(SELECT id FROM t_community_article WHERE user_id=?)", userId, userId, userId));
        counts.put("moderationActions", (long) jdbc.update(
                "DELETE FROM t_moderation_action WHERE target_user_id=? OR actor_id=? OR article_id IN " +
                        "(SELECT id FROM t_community_article WHERE user_id=?)", userId, userId, userId));
        counts.put("comments", (long) jdbc.update(
                "DELETE FROM t_community_comment WHERE user_id=? OR article_id IN " +
                        "(SELECT id FROM t_community_article WHERE user_id=?)", userId, userId));
        counts.put("likes", (long) jdbc.update(
                "DELETE FROM t_community_like WHERE user_id=? OR article_id IN " +
                        "(SELECT id FROM t_community_article WHERE user_id=?)", userId, userId));
        counts.put("favorites", (long) jdbc.update(
                "DELETE FROM t_community_favorite WHERE user_id=? OR article_id IN " +
                        "(SELECT id FROM t_community_article WHERE user_id=?)", userId, userId));
        counts.put("articles", (long) jdbc.update("DELETE FROM t_community_article WHERE user_id=?", userId));

        counts.put("planItems", (long) jdbc.update(
                "DELETE FROM t_travel_item WHERE day_id IN (SELECT id FROM t_travel_day WHERE plan_id IN " +
                        "(SELECT id FROM t_travel_plan WHERE user_id=?))", userId));
        counts.put("planTransport", (long) jdbc.update(
                "DELETE FROM t_transport_segment WHERE plan_id IN (SELECT id FROM t_travel_plan WHERE user_id=?)", userId));
        counts.put("planAccommodations", (long) jdbc.update(
                "DELETE FROM t_accommodation WHERE plan_id IN (SELECT id FROM t_travel_plan WHERE user_id=?)", userId));
        counts.put("planBudget", (long) jdbc.update(
                "DELETE FROM t_budget_item WHERE plan_id IN (SELECT id FROM t_travel_plan WHERE user_id=?)", userId));
        counts.put("planDays", (long) jdbc.update(
                "DELETE FROM t_travel_day WHERE plan_id IN (SELECT id FROM t_travel_plan WHERE user_id=?)", userId));
        counts.put("planVersions", (long) jdbc.update(
                "DELETE FROM t_plan_version WHERE plan_id IN (SELECT id FROM t_travel_plan WHERE user_id=?)", userId));
        counts.put("planProgress", (long) jdbc.update(
                "DELETE FROM t_travel_progress WHERE user_id=? OR plan_id IN (SELECT id FROM t_travel_plan WHERE user_id=?)",
                userId, userId));
        counts.put("planAdjustments", (long) jdbc.update(
                "DELETE FROM t_plan_adjustment WHERE user_id=? OR plan_id IN (SELECT id FROM t_travel_plan WHERE user_id=?)",
                userId, userId));
        counts.put("aiLogs", (long) jdbc.update(
                "DELETE FROM t_ai_generation_log WHERE user_id=? OR plan_id IN (SELECT id FROM t_travel_plan WHERE user_id=?)",
                userId, userId));
        counts.put("plans", (long) jdbc.update("DELETE FROM t_travel_plan WHERE user_id=?", userId));

        counts.put("chatMessages", (long) jdbc.update(
                "DELETE FROM t_chat_message WHERE user_id=? OR session_id IN (SELECT id FROM t_chat_session WHERE user_id=?)",
                userId, userId));
        counts.put("chatSessions", (long) jdbc.update("DELETE FROM t_chat_session WHERE user_id=?", userId));
        counts.put("notifications", (long) jdbc.update("DELETE FROM t_notification WHERE user_id=?", userId));
        counts.put("idempotency", (long) jdbc.update("DELETE FROM t_idempotency WHERE user_id=?", userId));

        List<AccountExportRequest> exports = exportMapper.selectByUserId(userId);
        long filesDeleted = 0;
        for (AccountExportRequest export : exports) {
            try {
                if (export.getFilePath() != null && Files.deleteIfExists(Path.of(export.getFilePath()))) {
                    filesDeleted++;
                }
            } catch (Exception e) {
                log.warn("删除注销用户的导出文件失败 exportId={} err={}", export.getId(), e.getClass().getSimpleName());
            }
        }
        counts.put("exportFiles", filesDeleted);
        counts.put("exportRequests", (long) jdbc.update("DELETE FROM t_account_export_request WHERE user_id=?", userId));

        if (oldUsername != null) {
            String anonymizedUsername = "deleted_" + userId;
            String randomPassword = passwordEncoder.encode(UUID.randomUUID().toString());
            counts.put("usersAnonymized", (long) jdbc.update(
                    "UPDATE t_user SET username=?, nickname=?, password_hash=?, avatar_url=NULL, bio=NULL, " +
                            "role='USER', status=1, deleted=1, token_version=token_version+1, last_login_time=NULL, " +
                            "update_time=? WHERE id=? AND deleted=0",
                    anonymizedUsername, "已注销用户", randomPassword, now, userId));
        } else {
            counts.put("usersAnonymized", 0L);
        }

        verifyGone(userId, oldUsername);
        String digest = digest(userId, requestId, now, counts);
        return new PurgeOutcome(counts, digest, oldUsername, now);
    }

    /** 清理后核验：按 userId 查询所有个人数据表均为 0；不按用户名查（同名新注册账号不属于旧用户）。 */
    private void verifyGone(Long userId, String oldUsername) {
        Map<String, String> checks = new LinkedHashMap<>();
        checks.put("activeUser", "SELECT COUNT(*) FROM t_user WHERE id=? AND deleted=0");
        checks.put("oldUsernameOnSameId", "SELECT COUNT(*) FROM t_user WHERE id=? AND deleted=0 AND username=?");
        checks.put("plans", "SELECT COUNT(*) FROM t_travel_plan WHERE user_id=?");
        checks.put("chatSessions", "SELECT COUNT(*) FROM t_chat_session WHERE user_id=?");
        checks.put("chatMessages", "SELECT COUNT(*) FROM t_chat_message WHERE user_id=?");
        checks.put("articles", "SELECT COUNT(*) FROM t_community_article WHERE user_id=?");
        checks.put("comments", "SELECT COUNT(*) FROM t_community_comment WHERE user_id=?");
        checks.put("likes", "SELECT COUNT(*) FROM t_community_like WHERE user_id=?");
        checks.put("favorites", "SELECT COUNT(*) FROM t_community_favorite WHERE user_id=?");
        checks.put("notifications", "SELECT COUNT(*) FROM t_notification WHERE user_id=?");
        checks.put("reports", "SELECT COUNT(*) FROM t_community_report WHERE reporter_id=? OR target_user_id=?");
        checks.put("appeals", "SELECT COUNT(*) FROM t_community_appeal WHERE appellant_id=?");
        checks.put("progress", "SELECT COUNT(*) FROM t_travel_progress WHERE user_id=?");
        checks.put("adjustments", "SELECT COUNT(*) FROM t_plan_adjustment WHERE user_id=?");
        checks.put("aiLogs", "SELECT COUNT(*) FROM t_ai_generation_log WHERE user_id=?");
        checks.put("idempotency", "SELECT COUNT(*) FROM t_idempotency WHERE user_id=?");
        checks.put("exports", "SELECT COUNT(*) FROM t_account_export_request WHERE user_id=?");
        for (Map.Entry<String, String> entry : checks.entrySet()) {
            String key = entry.getKey();
            long count;
            if ("oldUsernameOnSameId".equals(key)) {
                count = queryCount(entry.getValue(), userId, oldUsername == null ? "" : oldUsername);
            } else if ("reports".equals(key)) {
                count = queryCount(entry.getValue(), userId, userId);
            } else {
                count = queryCount(entry.getValue(), userId);
            }
            if (count != 0) {
                throw new IllegalStateException("deletion verification failed: " + key + "=" + count);
            }
        }
    }

    private long queryCount(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value;
    }

    private String digest(Long userId, Long requestId, LocalDateTime completedAt, Map<String, Long> counts) {
        try {
            Map<String, Object> canonical = new TreeMap<>();
            canonical.put("userId", userId);
            canonical.put("requestId", requestId);
            canonical.put("completedAt", completedAt.toString());
            canonical.put("counts", new TreeMap<>(counts));
            String json = objectMapper.writeValueAsString(canonical);
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(sha.digest(json.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("digest failed", e);
        }
    }

    /** 清理结果：各表删除/匿名字段计数、验证摘要、原用户名（仅用于本次核验，不写台账）。 */
    public record PurgeOutcome(Map<String, Long> counts, String digest, String oldUsername,
                               LocalDateTime completedAt) {
    }
}
