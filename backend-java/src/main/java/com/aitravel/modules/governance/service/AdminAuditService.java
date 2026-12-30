package com.aitravel.modules.governance.service;

import com.aitravel.common.api.ErrorCode;
import com.aitravel.common.api.PageResult;
import com.aitravel.common.exception.BizException;
import com.aitravel.common.web.CurrentUser;
import com.aitravel.modules.governance.dto.AdminAuditLogVO;
import com.aitravel.modules.governance.dto.AuditVerifyVO;
import com.aitravel.modules.governance.entity.AdminAuditHead;
import com.aitravel.modules.governance.entity.AdminAuditLog;
import com.aitravel.modules.governance.mapper.AdminAuditHeadMapper;
import com.aitravel.modules.governance.mapper.AdminAuditLogMapper;
import com.aitravel.modules.user.entity.User;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 管理员治理不可变审计。
 *
 * <p>链式字段：seq / prev_hash / event_id / event_time_utc / 主体 / 动作 / 结果 / 明细 / trace；
 * <b>seq 在链头行锁下由 last_seq+1 分配，并纳入 canonical JSON 与 SHA-256</b>。
 * 追加审计必须与业务处于同一事务；应用层 Mapper 只暴露 INSERT/SELECT。
 */
@Service
@RequiredArgsConstructor
public class AdminAuditService {

    public static final String ZERO_HASH = "0".repeat(64);
    private static final DateTimeFormatter UTC_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'");
    private static final long MAX_PAGE_SIZE = 100;

    private final AdminAuditLogMapper logMapper;
    private final AdminAuditHeadMapper headMapper;

    /** 追加一条审计事件（与调用方业务同事务）。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public AdminAuditLog append(AuditEntry entry) {
        if (entry.actorId() == null) {
            throw new IllegalArgumentException("audit actorId required");
        }
        AdminAuditHead head = headMapper.lockHead();
        if (head == null) {
            throw new IllegalStateException("admin audit head row is missing");
        }
        long nextSeq = (head.getLastSeq() == null ? 0 : head.getLastSeq()) + 1;
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        String traceId = entry.traceId() != null ? entry.traceId() : MDC.get("traceId");

        AdminAuditLog log = new AdminAuditLog();
        log.setSeq(nextSeq);
        log.setPrevHash(head.getLastHash());
        log.setEventId(UUID.randomUUID().toString().toLowerCase());
        log.setEventTimeUtc(LocalDateTime.ofInstant(now, ZoneOffset.UTC));
        log.setActorId(entry.actorId());
        log.setReviewerId(entry.reviewerId());
        log.setTargetUserId(entry.targetUserId());
        log.setAction(upper(entry.action()));
        log.setRole(upperOrNull(entry.role()));
        log.setResult(upper(entry.result()));
        log.setDetail(limit(normalize(entry.detail()), 500));
        log.setTraceId(limit(normalize(traceId), 64));
        log.setHash(computeHash(log));
        logMapper.insertLog(log);
        long newCount = (head.getRecordCount() == null ? 0 : head.getRecordCount()) + 1;
        int updated = headMapper.updateHead(nextSeq, log.getHash(), newCount);
        if (updated != 1) {
            throw new IllegalStateException("admin audit head update failed");
        }
        return log;
    }

    @Transactional(readOnly = true)
    public PageResult<AdminAuditLogVO> page(long page, long size) {
        requireAdmin();
        long safePage = Math.max(page, 1);
        long safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        long total = logMapper.countAll();
        List<AdminAuditLogVO> records = logMapper.selectPageAsc((safePage - 1) * safeSize, safeSize)
                .stream().map(this::toVO).toList();
        return PageResult.of(records, total, safePage, safeSize);
    }

    /**
     * 全表校验，不允许只验分页窗口。除哈希链外检查 seq 连续性并与 head 的
     * last_seq / last_hash / record_count 对齐；可选 expectedHeadHash 作为外部锚点。
     */
    @Transactional(readOnly = true)
    public AuditVerifyVO verify(String expectedHeadHash) {
        requireAdmin();
        String expected = null;
        if (expectedHeadHash != null && !expectedHeadHash.isBlank()) {
            expected = expectedHeadHash.trim().toLowerCase();
            if (!expected.matches("[0-9a-f]{64}")) {
                throw new BizException(ErrorCode.BAD_REQUEST, "expectedHeadHash 必须是 64 位十六进制");
            }
        }
        AdminAuditHead head = headMapper.selectHead();
        List<AdminAuditLog> logs = logMapper.selectAllAsc();
        List<AuditVerifyVO.Failure> failures = new ArrayList<>();

        long expectedSeq = 1;
        long count = 0;
        long lastSeq = 0;
        String expectedPrev = ZERO_HASH;
        String computedHead = ZERO_HASH;

        for (AdminAuditLog log : logs) {
            if (log.getSeq() == null || log.getSeq() != expectedSeq) {
                if (log.getSeq() != null && log.getSeq() > expectedSeq) {
                    failures.add(new AuditVerifyVO.Failure("MISSING_RECORD", expectedSeq,
                            "缺少 seq=" + expectedSeq + " 的记录，下一条实际 seq=" + log.getSeq()));
                } else {
                    failures.add(new AuditVerifyVO.Failure("SEQUENCE_ORDER_INVALID", log.getSeq(),
                            "审计序应按 1..N 连续递增"));
                }
            }
            if (!Objects.equals(log.getPrevHash(), expectedPrev)) {
                failures.add(new AuditVerifyVO.Failure("CHAIN_BROKEN", log.getSeq(),
                        "prev_hash 与前一条重算 hash 不一致"));
            }
            String computed = computeHash(log);
            if (!Objects.equals(computed, log.getHash())) {
                failures.add(new AuditVerifyVO.Failure("HASH_MISMATCH", log.getSeq(),
                        "记录内容重算 hash 与存储 hash 不一致"));
            }
            expectedPrev = computed;
            computedHead = computed;
            lastSeq = log.getSeq() == null ? lastSeq : log.getSeq();
            count++;
            expectedSeq = log.getSeq() == null ? expectedSeq + 1 : log.getSeq() + 1;
        }

        if (head == null) {
            failures.add(new AuditVerifyVO.Failure("HEAD_MISSING", null, "审计链头行缺失"));
        } else {
            long headLastSeq = head.getLastSeq() == null ? 0 : head.getLastSeq();
            long headCount = head.getRecordCount() == null ? 0 : head.getRecordCount();
            if (headLastSeq > lastSeq || headCount > count) {
                failures.add(new AuditVerifyVO.Failure("TAIL_TRUNCATED", lastSeq,
                        "日志尾部被截断：head 指向 seq=" + headLastSeq + " / " + headCount
                                + " 条，实际最后 seq=" + lastSeq + " / " + count + " 条"));
            }
            if (headLastSeq != lastSeq) {
                failures.add(new AuditVerifyVO.Failure("HEAD_MISMATCH", headLastSeq,
                        "head.last_seq=" + headLastSeq + " 与实际最后 seq=" + lastSeq + " 不一致"));
            }
            if (headCount != count) {
                failures.add(new AuditVerifyVO.Failure("RECORD_COUNT_MISMATCH", null,
                        "head.record_count=" + headCount + " 与实际条数 " + count + " 不一致"));
            }
            if (!Objects.equals(head.getLastHash(), computedHead)) {
                failures.add(new AuditVerifyVO.Failure("HEAD_HASH_MISMATCH", headLastSeq,
                        "head.last_hash 与全链重算 hash 不一致"));
            }
        }
        if (expected != null && !Objects.equals(expected, computedHead)) {
            failures.add(new AuditVerifyVO.Failure("EXTERNAL_ANCHOR_MISMATCH", lastSeq,
                    "外部锚点 expectedHeadHash 与全链重算 hash 不一致（疑似尾截断/整链重写）"));
        }

        AuditVerifyVO vo = new AuditVerifyVO();
        vo.setOk(failures.isEmpty());
        vo.setCount(count);
        vo.setLastSeq(lastSeq);
        vo.setComputedHeadHash(computedHead);
        vo.setExpectedHeadHash(expected);
        if (head != null) {
            AuditVerifyVO.Head recorded = new AuditVerifyVO.Head();
            recorded.setLastSeq(head.getLastSeq());
            recorded.setLastHash(head.getLastHash());
            recorded.setRecordCount(head.getRecordCount());
            vo.setRecordedHead(recorded);
        }
        vo.setFailures(failures);
        return vo;
    }

    private AdminAuditLogVO toVO(AdminAuditLog log) {
        AdminAuditLogVO vo = new AdminAuditLogVO();
        vo.setSeq(log.getSeq());
        vo.setEventId(log.getEventId());
        vo.setEventTimeUtc(formatUtc(log.getEventTimeUtc()));
        vo.setActorId(log.getActorId());
        vo.setReviewerId(log.getReviewerId());
        vo.setTargetUserId(log.getTargetUserId());
        vo.setAction(log.getAction());
        vo.setRole(log.getRole());
        vo.setResult(log.getResult());
        vo.setDetail(log.getDetail());
        vo.setTraceId(log.getTraceId());
        vo.setPrevHash(log.getPrevHash());
        vo.setHash(log.getHash());
        return vo;
    }

    /** 审计查看与全链校验仅 ADMIN（与角色变更治理同口径，服务端强制）。 */
    private void requireAdmin() {
        User current = CurrentUser.requireUser();
        if (current.getStatus() == null || current.getStatus() != 0
                || !"ADMIN".equalsIgnoreCase(current.getRole())) {
            throw new BizException(ErrorCode.FORBIDDEN, "需要管理员权限");
        }
    }

    /**
     * 规范 JSON：固定字段顺序、无多余空白、null 显式，字符串 NFC 后 UTF-8。
     * 与 SQL/文档测试向量保持一致，不依赖平台默认编码或时区。
     */
    public String canonicalJson(AdminAuditLog log) {
        StringBuilder sb = new StringBuilder(512);
        sb.append('{');
        fieldNumber(sb, "seq", log.getSeq()).append(',');
        fieldString(sb, "prev_hash", log.getPrevHash()).append(',');
        fieldString(sb, "event_id", log.getEventId()).append(',');
        fieldString(sb, "event_time_utc", formatUtc(log.getEventTimeUtc())).append(',');
        fieldId(sb, "actor_id", log.getActorId()).append(',');
        fieldId(sb, "reviewer_id", log.getReviewerId()).append(',');
        fieldId(sb, "target_user_id", log.getTargetUserId()).append(',');
        fieldString(sb, "action", upper(log.getAction())).append(',');
        fieldString(sb, "role", upperOrNull(log.getRole())).append(',');
        fieldString(sb, "result", upper(log.getResult())).append(',');
        fieldString(sb, "detail", normalize(log.getDetail())).append(',');
        fieldString(sb, "trace_id", normalize(log.getTraceId()));
        sb.append('}');
        return sb.toString();
    }

    public String computeHash(AdminAuditLog log) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(canonicalJson(log).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (Exception e) {
            throw new IllegalStateException("audit hash calculation failed", e);
        }
    }

    public String formatUtc(LocalDateTime utc) {
        return utc == null ? null : UTC_MILLIS.format(utc);
    }

    private StringBuilder fieldNumber(StringBuilder sb, String name, Long value) {
        return sb.append('"').append(name).append("\":").append(value == null ? "null" : value);
    }

    private StringBuilder fieldId(StringBuilder sb, String name, Long value) {
        sb.append('"').append(name).append("\":");
        if (value == null) {
            sb.append("null");
        } else {
            sb.append('"').append(value).append('"');
        }
        return sb;
    }

    private StringBuilder fieldString(StringBuilder sb, String name, String value) {
        sb.append('"').append(name).append("\":");
        if (value == null) {
            sb.append("null");
        } else {
            appendJsonString(sb, normalize(value));
        }
        return sb;
    }

    private void appendJsonString(StringBuilder sb, String value) {
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    /** 统一 NFC、CRLF→LF、去除 NUL；写入与重算使用同一函数。 */
    public String normalize(String value) {
        if (value == null) {
            return null;
        }
        String s = Normalizer.normalize(value, Normalizer.Form.NFC);
        s = s.replace("\r\n", "\n").replace('\r', '\n').replace("\u0000", "");
        return s;
    }

    private String limit(String value, int maxChars) {
        if (value == null || value.length() <= maxChars) {
            return value;
        }
        return value.substring(0, maxChars);
    }

    private String upper(String value) {
        return value == null ? null : value.trim().toUpperCase();
    }

    private String upperOrNull(String value) {
        return value == null ? null : value.trim().toUpperCase();
    }

    /** 审计事件内容（不含凭据）。 */
    public record AuditEntry(Long actorId, Long reviewerId, Long targetUserId,
                             String action, String role, String result,
                             String detail, String traceId) {
    }
}
