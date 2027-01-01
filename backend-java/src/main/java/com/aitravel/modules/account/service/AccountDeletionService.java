package com.aitravel.modules.account.service;

import com.aitravel.common.api.ErrorCode;
import com.aitravel.common.exception.BizException;
import com.aitravel.common.web.CurrentUser;
import com.aitravel.modules.account.dto.CancelDeletionRequest;
import com.aitravel.modules.account.dto.DeletionRequestVO;
import com.aitravel.modules.account.entity.AccountDeletionRequest;
import com.aitravel.modules.account.entity.PrivacyAuditLog;
import com.aitravel.modules.account.mapper.AccountDeletionRequestMapper;
import com.aitravel.modules.user.entity.User;
import com.aitravel.modules.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 账号注销：7 天冷静期申请、立即隐藏公开内容、撤回恢复、定时到期清理、备份恢复台账重放。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AccountDeletionService {

    private static final int COOLING_OFF_DAYS = 7;

    private final UserMapper userMapper;
    private final PasswordEncoder passwordEncoder;
    private final JdbcTemplate jdbc;
    private final AccountDeletionRequestMapper deletionMapper;
    private final AccountDeletionProcessor processor;
    private final PrivacyAuditService auditService;
    private final DeletionLedgerService ledgerService;

    @Transactional(rollbackFor = Exception.class)
    public DeletionRequestVO requestDeletion(String password) {
        User current = CurrentUser.requireUser();
        User user = userMapper.selectByIdForUpdate(current.getId());
        if (user == null) {
            auditFailure(current.getId(), current.getId(), "DELETE_REQUEST", "reason=USER_NOT_FOUND");
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        if (password == null || !passwordEncoder.matches(password, user.getPasswordHash())) {
            auditFailure(user.getId(), user.getId(), "DELETE_REQUEST", "reason=REAUTH_FAILED");
            throw new BizException(ErrorCode.REAUTH_FAILED);
        }
        if (!"USER".equalsIgnoreCase(user.getRole())) {
            auditFailure(user.getId(), user.getId(), "DELETE_REQUEST", "reason=ROLE_NOT_USER");
            throw new BizException(ErrorCode.FORBIDDEN, "管理角色需先完成角色移交或撤权后再申请注销");
        }
        AccountDeletionRequest existing = deletionMapper.lockPendingByUserId(user.getId());
        if (existing != null) {
            auditFailure(user.getId(), user.getId(), "DELETE_REQUEST", "reason=ALREADY_PENDING");
            throw new BizException(ErrorCode.ACCOUNT_DELETION_ALREADY_PENDING);
        }
        if (user.getStatus() == null || user.getStatus() != 0) {
            auditFailure(user.getId(), user.getId(), "DELETE_REQUEST", "reason=ACCOUNT_DISABLED");
            throw new BizException(ErrorCode.ACCOUNT_DISABLED);
        }

        LocalDateTime now = LocalDateTime.now();
        LocalDateTime executeAt = now.plusDays(COOLING_OFF_DAYS);
        AccountDeletionRequest request = new AccountDeletionRequest();
        request.setUserId(user.getId());
        request.setStatus(AccountDeletionRequest.PENDING);
        request.setActiveKey(String.valueOf(user.getId()));
        request.setRequestedAt(now);
        request.setExecuteAt(executeAt);
        request.setRetryCount(0);
        request.setCreateTime(now);
        request.setUpdateTime(now);
        try {
            deletionMapper.insert(request);
        } catch (DuplicateKeyException e) {
            auditFailure(user.getId(), user.getId(), "DELETE_REQUEST", "reason=ALREADY_PENDING");
            throw new BizException(ErrorCode.ACCOUNT_DELETION_ALREADY_PENDING);
        }

        hidePublicContent(user.getId(), now);
        jdbc.update("UPDATE t_user SET status=1, token_version=token_version+1, update_time=? WHERE id=?",
                now, user.getId());

        auditService.append(user.getId(), user.getId(), PrivacyAuditLog.DELETE_REQUEST,
                "requestId=" + request.getId() + "; executeAt=" + executeAt);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("userId", user.getId());
        fields.put("requestId", request.getId());
        fields.put("scope", List.of("account", "plans", "chats", "community", "notifications", "exports"));
        fields.put("submittedAt", now.toString());
        fields.put("executeAt", executeAt.toString());
        fields.put("status", "PENDING");
        ledgerService.append("DELETE_REQUEST", fields);
        log.info("账号注销申请受理 userId={} requestId={} executeAt={}", user.getId(), request.getId(), executeAt);

        DeletionRequestVO vo = new DeletionRequestVO();
        vo.setRequestId(request.getId());
        vo.setStatus(request.getStatus());
        vo.setRequestedAt(now);
        vo.setExecuteAt(executeAt);
        vo.setMessage("注销申请已受理，账号已禁用、公开内容已下架；7 天内可凭用户名和密码撤回，到期后删除并匿名化。");
        return vo;
    }

    @Transactional(rollbackFor = Exception.class)
    public String cancelDeletion(CancelDeletionRequest req) {
        String username = req.getUsername() == null ? "" : req.getUsername().trim();
        User user = userMapper.selectByUsernameForUpdate(username);
        if (user == null || req.getPassword() == null
                || !passwordEncoder.matches(req.getPassword(), user.getPasswordHash())) {
            auditFailure(user == null ? 0L : user.getId(), 0L, "DELETE_CANCEL", "reason=REAUTH_FAILED");
            throw new BizException(ErrorCode.REAUTH_FAILED);
        }
        AccountDeletionRequest request = deletionMapper.lockPendingByUserId(user.getId());
        if (request == null) {
            auditFailure(user.getId(), 0L, "DELETE_CANCEL", "reason=NOT_PENDING");
            throw new BizException(ErrorCode.ACCOUNT_DELETION_NOT_PENDING);
        }
        LocalDateTime now = LocalDateTime.now();
        if (request.getExecuteAt() == null || !now.isBefore(request.getExecuteAt())) {
            auditFailure(user.getId(), 0L, "DELETE_CANCEL", "reason=EXPIRED");
            throw new BizException(ErrorCode.ACCOUNT_DELETION_EXPIRED);
        }
        restorePublicContent(user.getId(), now);
        jdbc.update("UPDATE t_user SET status=0, update_time=? WHERE id=? AND deleted=0", now, user.getId());
        jdbc.update("UPDATE t_account_deletion_request SET status='CANCELED', canceled_at=?, active_key=NULL, " +
                "update_time=? WHERE id=? AND status='PENDING'", now, now, request.getId());
        auditService.append(user.getId(), user.getId(), PrivacyAuditLog.DELETE_CANCEL,
                "requestId=" + request.getId());
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("userId", user.getId());
        fields.put("requestId", request.getId());
        fields.put("canceledAt", now.toString());
        fields.put("status", "CANCELED");
        ledgerService.append("DELETE_CANCEL", fields);
        log.info("账号注销申请已撤回 userId={} requestId={}", user.getId(), request.getId());
        return "注销申请已撤回，账号与内容已恢复，请重新登录。";
    }

    /** 定时清理到期注销申请；单个失败不影响其他用户，失败保持在 PENDING 下一轮重试。 */
    @Scheduled(fixedDelayString = "${app.privacy.deletion-sweep-ms:60000}",
            initialDelayString = "${app.privacy.deletion-initial-delay-ms:15000}")
    public void sweepDue() {
        List<Long> ids;
        try {
            ids = deletionMapper.selectDueIds(LocalDateTime.now(), 50);
        } catch (RuntimeException e) {
            log.warn("查询到期注销申请失败 err={}", e.getClass().getSimpleName());
            return;
        }
        for (Long id : ids) {
            try {
                processor.purgeDueRequest(id);
            } catch (RuntimeException e) {
                log.error("清理到期注销申请失败 requestId={} err={}", id, e.getClass().getSimpleName());
            }
        }
    }

    /** 管理员按独立台账重放 DELETE_COMPLETE（恢复备份后、切流前调用；幂等）。 */
    public Map<String, Object> replayFromLedger() {
        requireAdmin();
        List<Map<String, Object>> entries = ledgerService.readEntries();
        Map<Long, Long> latestByUser = new LinkedHashMap<>();
        for (Map<String, Object> entry : entries) {
            if (!"DELETE_COMPLETE".equals(entry.get("event"))) {
                continue;
            }
            Long userId = asLong(entry.get("userId"));
            if (userId != null) {
                latestByUser.put(userId, asLong(entry.get("requestId")));
            }
        }
        Map<String, Long> totals = new LinkedHashMap<>();
        List<Long> failed = new ArrayList<>();
        for (Map.Entry<Long, Long> item : latestByUser.entrySet()) {
            try {
                AccountDeletionProcessor.PurgeOutcome outcome = processor.replayUser(item.getKey(), item.getValue());
                for (Map.Entry<String, Long> c : outcome.counts().entrySet()) {
                    totals.merge(c.getKey(), c.getValue(), Long::sum);
                }
            } catch (RuntimeException e) {
                log.error("注销台账重放失败 userId={} err={}", item.getKey(), e.getClass().getSimpleName());
                failed.add(item.getKey());
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("usersReplayed", latestByUser.size() - failed.size());
        result.put("failedUsers", failed);
        result.put("counts", totals);
        return result;
    }

    private void hidePublicContent(Long userId, LocalDateTime now) {
        List<Map<String, Object>> groups = jdbc.queryForList(
                "SELECT article_id, COUNT(*) AS c FROM t_community_comment " +
                        "WHERE user_id=? AND status='PUBLISHED' AND deleted=0 AND pending_deletion=0 GROUP BY article_id",
                userId);
        for (Map<String, Object> row : groups) {
            long c = ((Number) row.get("c")).longValue();
            jdbc.update("UPDATE t_community_article SET comment_count=GREATEST(comment_count-?,0) WHERE id=?",
                    c, row.get("article_id"));
        }
        jdbc.update("UPDATE t_community_comment SET pending_deletion=1, update_time=? " +
                "WHERE user_id=? AND deleted=0 AND pending_deletion=0", now, userId);
        jdbc.update("UPDATE t_community_article SET pending_deletion=1, update_time=? " +
                "WHERE user_id=? AND deleted=0 AND pending_deletion=0", now, userId);
    }

    private void restorePublicContent(Long userId, LocalDateTime now) {
        List<Map<String, Object>> groups = jdbc.queryForList(
                "SELECT article_id, COUNT(*) AS c FROM t_community_comment " +
                        "WHERE user_id=? AND status='PUBLISHED' AND deleted=0 AND pending_deletion=1 GROUP BY article_id",
                userId);
        for (Map<String, Object> row : groups) {
            long c = ((Number) row.get("c")).longValue();
            jdbc.update("UPDATE t_community_article SET comment_count=comment_count+? WHERE id=?",
                    c, row.get("article_id"));
        }
        jdbc.update("UPDATE t_community_comment SET pending_deletion=0, update_time=? " +
                "WHERE user_id=? AND pending_deletion=1", now, userId);
        jdbc.update("UPDATE t_community_article SET pending_deletion=0, update_time=? " +
                "WHERE user_id=? AND pending_deletion=1", now, userId);
    }

    private void requireAdmin() {
        User current = CurrentUser.requireUser();
        if (current.getStatus() == null || current.getStatus() != 0
                || !"ADMIN".equalsIgnoreCase(current.getRole())) {
            auditFailure(current.getId(), current.getId(), "DELETE_REPLAY", "reason=FORBIDDEN");
            throw new BizException(ErrorCode.FORBIDDEN, "需要管理员权限");
        }
    }

    /** 失败/拒绝尝试写隐私审计；写失败不影响原始业务错误返回。 */
    private void auditFailure(Long userId, Long actorId, String action, String detail) {
        try {
            auditService.appendFailure(userId, actorId, action, detail);
        } catch (RuntimeException e) {
            log.warn("隐私失败审计写入失败 action={} err={}", action, e.getClass().getSimpleName());
        }
    }

    private Long asLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
