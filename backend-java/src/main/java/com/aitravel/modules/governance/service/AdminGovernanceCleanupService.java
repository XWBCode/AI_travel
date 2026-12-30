package com.aitravel.modules.governance.service;

import com.aitravel.modules.governance.entity.AdminRoleChange;
import com.aitravel.modules.governance.mapper.AdminRoleChangeMapper;
import com.aitravel.modules.governance.mapper.BootstrapAttemptMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/** 过期角色申请与限流桶清理；只改状态不改变任何用户角色。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminGovernanceCleanupService {

    private final AdminRoleChangeMapper changeMapper;
    private final BootstrapAttemptMapper attemptMapper;
    private final AdminAuditService auditService;

    @Scheduled(fixedDelay = 3_600_000L, initialDelay = 60_000L)
    @Transactional(rollbackFor = Exception.class)
    public void expireRequestsAndCleanupAttempts() {
        LocalDateTime now = LocalDateTime.now();
        List<AdminRoleChange> expired = changeMapper.lockExpired();
        for (AdminRoleChange c : expired) {
            String originalStatus = c.getStatus();
            c.setStatus(AdminRoleChange.EXPIRED);
            c.setActiveKey(null);
            c.setUpdateTime(now);
            int updated = changeMapper.update(null, Wrappers.<AdminRoleChange>lambdaUpdate()
                    .eq(AdminRoleChange::getId, c.getId())
                    .eq(AdminRoleChange::getStatus, originalStatus)
                    .set(AdminRoleChange::getStatus, AdminRoleChange.EXPIRED)
                    .set(AdminRoleChange::getActiveKey, null)
                    .set(AdminRoleChange::getUpdateTime, now));
            if (updated == 1) {
                auditService.append(new AdminAuditService.AuditEntry(
                        c.getInitiatorId(), null, c.getTargetUserId(), "ROLE_CHANGE_EXPIRE",
                        c.getRole(), "EXPIRED", "角色申请超过 24 小时自动过期，未改变任何角色", null));
            }
        }
        attemptMapper.deleteOld();
        if (!expired.isEmpty()) {
            log.info("角色申请过期清理 count={}", expired.size());
        }
    }
}
