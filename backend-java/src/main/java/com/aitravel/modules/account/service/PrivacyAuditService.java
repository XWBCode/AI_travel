package com.aitravel.modules.account.service;

import com.aitravel.modules.account.entity.PrivacyAuditLog;
import com.aitravel.modules.account.mapper.PrivacyAuditLogMapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 隐私请求只追加审计（注销/导出/重放）：成功记录与业务同事务（MANDATORY）；
 * 失败/拒绝尝试使用独立事务（REQUIRES_NEW）落 FAIL 记录，避免随业务异常回滚而丢失。
 */
@Service
@RequiredArgsConstructor
public class PrivacyAuditService {

    private final PrivacyAuditLogMapper auditMapper;

    @Transactional(propagation = Propagation.MANDATORY)
    public void append(Long userId, Long actorId, String action, String detail) {
        insertLog(userId, actorId, action, "OK", detail);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void appendFailure(Long userId, Long actorId, String action, String detail) {
        insertLog(userId == null ? 0L : userId, actorId == null ? 0L : actorId, action, "FAIL", detail);
    }

    private void insertLog(Long userId, Long actorId, String action, String result, String detail) {
        PrivacyAuditLog log = new PrivacyAuditLog();
        log.setId(IdWorker.getId());
        log.setUserId(userId);
        log.setActorId(actorId);
        log.setAction(truncate(action == null ? null : action.trim().toUpperCase(), 48));
        log.setResult(result);
        log.setDetail(truncate(detail == null ? null : detail.replace("\u0000", "").trim(), 500));
        log.setTraceId(truncate(MDC.get("traceId"), 64));
        log.setCreateTime(LocalDateTime.now());
        auditMapper.insertLog(log);
    }

    private String truncate(String value, int max) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
