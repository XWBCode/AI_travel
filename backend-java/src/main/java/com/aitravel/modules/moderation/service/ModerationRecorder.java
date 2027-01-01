package com.aitravel.modules.moderation.service;

import com.aitravel.modules.moderation.entity.ModerationAction;
import com.aitravel.modules.moderation.entity.ModerationAuditLog;
import com.aitravel.modules.moderation.mapper.ModerationActionMapper;
import com.aitravel.modules.moderation.mapper.ModerationAuditLogMapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 审核记录与处置记录写入器。
 *
 * <p>传播级别为 MANDATORY：必须与业务状态写入处于同一事务；业务回滚时审核/处置记录一同回滚，
 * 杜绝「处置成功但没有记录」或「记录成功但处置回滚」的分叉。
 */
@Service
@RequiredArgsConstructor
public class ModerationRecorder {

    private static final int MAX_REASON = 300;
    private static final int MAX_DETAIL = 500;
    private static final long APPEAL_DAYS = 7;

    private final ModerationAuditLogMapper auditMapper;
    private final ModerationActionMapper actionMapper;

    @Transactional(propagation = Propagation.MANDATORY)
    public void audit(Long actorId, String action, String targetType, Long targetId,
                      Long articleId, Long targetUserId, String reason,
                      String beforeStatus, String afterStatus, String detail) {
        if (actorId == null) {
            throw new IllegalArgumentException("audit actorId required");
        }
        if (action == null || action.isBlank() || targetType == null || targetId == null) {
            throw new IllegalArgumentException("audit action/target required");
        }
        ModerationAuditLog log = new ModerationAuditLog();
        log.setId(IdWorker.getId());
        log.setActorId(actorId);
        log.setAction(limit(upper(action), 32));
        log.setTargetType(limit(upper(targetType), 16));
        log.setTargetId(targetId);
        log.setArticleId(articleId);
        log.setTargetUserId(targetUserId);
        log.setReason(limit(normalize(reason), MAX_REASON));
        log.setBeforeStatus(limit(upper(beforeStatus), 32));
        log.setAfterStatus(limit(upper(afterStatus), 32));
        log.setDetail(limit(normalize(detail), MAX_DETAIL));
        log.setTraceId(limit(normalize(MDC.get("traceId")), 64));
        log.setCreateTime(LocalDateTime.now());
        auditMapper.insertLog(log);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public ModerationAction createAction(String actionType, String targetType, Long targetId,
                                         Long articleId, Long targetUserId, Long actorId,
                                         String origin, Long reportId, String reason,
                                         String beforeStatus, String afterStatus, LocalDateTime now) {
        ModerationAction action = new ModerationAction();
        action.setActionType(upper(actionType));
        action.setTargetType(upper(targetType));
        action.setTargetId(targetId);
        action.setArticleId(articleId);
        action.setTargetUserId(targetUserId);
        action.setActorId(actorId);
        action.setOrigin(upper(origin));
        action.setReportId(reportId);
        action.setReason(limit(normalize(reason), MAX_REASON));
        action.setBeforeStatus(upper(beforeStatus));
        action.setAfterStatus(upper(afterStatus));
        action.setAppealable(1);
        action.setAppealDeadline(now.plusDays(APPEAL_DAYS));
        action.setCreateTime(now);
        actionMapper.insert(action);
        return action;
    }

    private String normalize(String value) {
        return value == null ? null : value.trim().replace("\u0000", "");
    }

    private String limit(String value, int max) {
        if (value == null) {
            return null;
        }
        String v = value.trim();
        if (v.isEmpty()) {
            return null;
        }
        return v.length() <= max ? v : v.substring(0, max);
    }

    private String upper(String value) {
        return value == null ? null : value.trim().toUpperCase();
    }
}
