package com.aitravel.modules.governance.service;

import com.aitravel.common.api.ErrorCode;
import com.aitravel.common.exception.BizException;
import com.aitravel.common.web.CurrentUser;
import com.aitravel.modules.governance.dto.BootstrapStatusVO;
import com.aitravel.modules.governance.entity.CommunityAdminState;
import com.aitravel.modules.governance.mapper.CommunityAdminStateMapper;
import com.aitravel.modules.user.entity.User;
import com.aitravel.modules.user.mapper.UserMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;

/**
 * 部署期双人初始化仪式：
 * INITIAL --PRIMARY_USER + 独立凭据 + 当前密码--> PRIMARY_DONE
 * PRIMARY_DONE --SECONDARY_USER（≠primary）+ 独立凭据 + 当前密码--> CLOSED（永久关闭）。
 *
 * <p>凭据只从部署环境读取并只在内存比较；不写库、不进日志/审计/响应。
 * 成功后 role 提升不改 token_version（权限每次请求查库即时生效）。
 */
@Service
@RequiredArgsConstructor
public class AdminBootstrapService {

    private final CommunityAdminStateMapper stateMapper;
    private final UserMapper userMapper;
    private final PasswordEncoder passwordEncoder;
    private final BootstrapAttemptService attemptService;
    private final AdminAuditService auditService;

    @Value("${COMMUNITY_BOOTSTRAP_PRIMARY_TOKEN:}")
    private String primaryToken;
    @Value("${COMMUNITY_BOOTSTRAP_PRIMARY_USER:}")
    private String primaryUser;
    @Value("${COMMUNITY_BOOTSTRAP_SECONDARY_TOKEN:}")
    private String secondaryToken;
    @Value("${COMMUNITY_BOOTSTRAP_SECONDARY_USER:}")
    private String secondaryUser;
    @Value("${COMMUNITY_BOOTSTRAP_DEADLINE:}")
    private String deadlineRaw;

    @Transactional(readOnly = true)
    public BootstrapStatusVO status() {
        User current = CurrentUser.requireUser();
        CommunityAdminState state = stateMapper.selectState();
        String phase = state == null ? CommunityAdminState.CLOSED : state.getPhase();
        boolean configOk = configurationValid();
        boolean deadlineOk = deadlineValid();
        BootstrapStatusVO vo = new BootstrapStatusVO();
        vo.setPhase(phase);
        if (CommunityAdminState.CLOSED.equals(phase)) {
            vo.setPrimaryAvailable(false);
            vo.setSecondaryAvailable(false);
            vo.setReason("CLOSED");
            return vo;
        }
        if (!configOk) {
            vo.setPrimaryAvailable(false);
            vo.setSecondaryAvailable(false);
            vo.setReason("NOT_CONFIGURED");
            return vo;
        }
        if (!deadlineOk) {
            vo.setPrimaryAvailable(false);
            vo.setSecondaryAvailable(false);
            vo.setReason("DEADLINE_PASSED");
            return vo;
        }
        if (CommunityAdminState.INITIAL.equals(phase)) {
            boolean noAdmin = userMapper.countAllAdmins() == 0;
            vo.setPrimaryAvailable(noAdmin);
            vo.setSecondaryAvailable(false);
            vo.setReason(noAdmin ? "AVAILABLE" : "ADMIN_EXISTS");
        } else if (CommunityAdminState.PRIMARY_DONE.equals(phase)) {
            vo.setPrimaryAvailable(false);
            vo.setSecondaryAvailable(true);
            vo.setReason("WAITING_FOR_SECONDARY");
        } else {
            // 未知 phase 一律失败关闭
            vo.setPrimaryAvailable(false);
            vo.setSecondaryAvailable(false);
            vo.setReason("CLOSED");
        }
        // 仅返回可用性，绝不返回配置用户名/deadline/凭据；current 读取用于确保必须登录
        return vo;
    }

    @Transactional(rollbackFor = Exception.class)
    public BootstrapStatusVO bootstrapPrimary(String password, String token, String ip) {
        User current = requireLogin();
        if (attemptService.isLocked(current.getUsername(), ip)) {
            throw new BizException(ErrorCode.RATE_LIMITED, "管理员初始化尝试过多，请稍后再试");
        }
        CommunityAdminState state = requireState();
        if (!CommunityAdminState.INITIAL.equals(state.getPhase())) {
            throw unavailable();
        }
        if (!configurationValid() || !deadlineValid()) {
            throw unavailable();
        }
        if (!credentialsValid(current, password, token, primaryUser, primaryToken)) {
            failBootstrap(current, ip);
        }

        // 成功路径：锁定状态与用户后再次校验，防并发产生两个“首位管理员”
        CommunityAdminState lockedState = stateMapper.lockState();
        if (lockedState == null || !CommunityAdminState.INITIAL.equals(lockedState.getPhase())) {
            throw new BizException(ErrorCode.ADMIN_ROLE_REQUEST_STATE_INVALID, "初始化状态已变化，请刷新");
        }
        if (userMapper.countAllAdmins() != 0) {
            throw new BizException(ErrorCode.ADMIN_ROLE_REQUEST_STATE_INVALID, "系统已存在管理员");
        }
        User lockedUser = userMapper.selectByIdForUpdate(current.getId());
        if (lockedUser == null || lockedUser.getStatus() == null || lockedUser.getStatus() != 0
                || !lockedUser.getUsername().equals(primaryUser.trim())
                || "ADMIN".equalsIgnoreCase(lockedUser.getRole())) {
            throw unavailable();
        }
        promote(lockedUser);
        attemptService.resetUserOnSuccess(lockedUser.getUsername());
        int updated = stateMapper.updateState(CommunityAdminState.PRIMARY_DONE, lockedUser.getId(), null, null);
        if (updated != 1) {
            throw new IllegalStateException("admin state update failed");
        }
        auditService.append(new AdminAuditService.AuditEntry(
                lockedUser.getId(), null, lockedUser.getId(), "BOOTSTRAP_PRIMARY", "ADMIN", "SUCCESS",
                "部署期双人初始化：第一位管理员完成，等待第二位管理员独立初始化", null));
        return status();
    }

    @Transactional(rollbackFor = Exception.class)
    public BootstrapStatusVO bootstrapSecondary(String password, String token, String ip) {
        User current = requireLogin();
        if (attemptService.isLocked(current.getUsername(), ip)) {
            throw new BizException(ErrorCode.RATE_LIMITED, "管理员初始化尝试过多，请稍后再试");
        }
        CommunityAdminState state = requireState();
        if (!CommunityAdminState.PRIMARY_DONE.equals(state.getPhase())) {
            throw unavailable();
        }
        if (!configurationValid() || !deadlineValid()) {
            throw unavailable();
        }
        if (state.getPrimaryAdminId() != null
                && state.getPrimaryAdminId().equals(current.getId())) {
            failBootstrap(current, ip);
        }
        if (!credentialsValid(current, password, token, secondaryUser, secondaryToken)) {
            failBootstrap(current, ip);
        }

        CommunityAdminState lockedState = stateMapper.lockState();
        if (lockedState == null || !CommunityAdminState.PRIMARY_DONE.equals(lockedState.getPhase())) {
            throw new BizException(ErrorCode.ADMIN_ROLE_REQUEST_STATE_INVALID, "初始化状态已变化，请刷新");
        }
        if (lockedState.getPrimaryAdminId() != null
                && lockedState.getPrimaryAdminId().equals(current.getId())) {
            throw unavailable();
        }
        if (userMapper.countAllAdmins() != 1) {
            throw new BizException(ErrorCode.ADMIN_ROLE_REQUEST_STATE_INVALID, "系统管理员数量异常，无法完成初始化");
        }
        User lockedUser = userMapper.selectByIdForUpdate(current.getId());
        if (lockedUser == null || lockedUser.getStatus() == null || lockedUser.getStatus() != 0
                || !lockedUser.getUsername().equals(secondaryUser.trim())
                || !"USER".equalsIgnoreCase(lockedUser.getRole())) {
            throw unavailable();
        }
        promote(lockedUser);
        attemptService.resetUserOnSuccess(lockedUser.getUsername());
        LocalDateTime now = LocalDateTime.now();
        int updated = stateMapper.updateState(CommunityAdminState.CLOSED,
                lockedState.getPrimaryAdminId(), lockedUser.getId(), now);
        if (updated != 1) {
            throw new IllegalStateException("admin state update failed");
        }
        auditService.append(new AdminAuditService.AuditEntry(
                lockedUser.getId(), null, lockedUser.getId(), "BOOTSTRAP_SECONDARY", "ADMIN", "SUCCESS",
                "部署期双人初始化：第二位管理员完成，初始化通道永久关闭", null));
        auditService.append(new AdminAuditService.AuditEntry(
                lockedUser.getId(), null, lockedUser.getId(), "BOOTSTRAP_CLOSED", "ADMIN", "SUCCESS",
                "管理员初始化通道永久关闭（phase=CLOSED）", null));
        return status();
    }

    private void promote(User user) {
        int updated = userMapper.update(null, Wrappers.<User>lambdaUpdate()
                .eq(User::getId, user.getId())
                .eq(User::getStatus, 0)
                .set(User::getRole, "ADMIN"));
        if (updated != 1) {
            throw new IllegalStateException("admin user promotion failed");
        }
    }

    private void failBootstrap(User current, String ip) {
        BootstrapAttemptService.LockOutcome outcome =
                attemptService.recordFailure(current.getUsername(), ip, current.getId());
        if (outcome.locked()) {
            throw new BizException(ErrorCode.RATE_LIMITED, "管理员初始化尝试过多，请稍后再试");
        }
        throw unavailable();
    }

    private boolean credentialsValid(User current, String providedPassword, String providedToken,
                                     String expectedUser, String expectedToken) {
        if (current == null || expectedUser == null || expectedToken == null
                || expectedUser.isBlank() || expectedToken.isBlank()
                || providedPassword == null || providedToken == null) {
            return false;
        }
        if (!expectedUser.trim().equals(current.getUsername())) {
            return false;
        }
        boolean tokenOk = MessageDigest.isEqual(
                expectedToken.getBytes(StandardCharsets.UTF_8),
                providedToken.getBytes(StandardCharsets.UTF_8));
        if (!tokenOk) {
            return false;
        }
        return current.getPasswordHash() != null
                && passwordEncoder.matches(providedPassword, current.getPasswordHash());
    }

    private User requireLogin() {
        User current = CurrentUser.requireUser();
        if (current.getStatus() == null || current.getStatus() != 0) {
            throw new BizException(ErrorCode.TOKEN_INVALID);
        }
        return current;
    }

    private CommunityAdminState requireState() {
        CommunityAdminState state = stateMapper.selectState();
        if (state == null) {
            throw unavailable();
        }
        return state;
    }

    private BizException unavailable() {
        return new BizException(ErrorCode.FORBIDDEN, "管理员初始化不可用或凭据无效");
    }

    private boolean configurationValid() {
        if (isBlank(primaryToken) || isBlank(secondaryToken)) {
            return false;
        }
        if (isBlank(primaryUser) || isBlank(secondaryUser)) {
            return false;
        }
        if (primaryUser.trim().equals(secondaryUser.trim())) {
            return false;
        }
        // 两个独立高熵凭据不得相同；常量时间比较，不输出任何值
        return !MessageDigest.isEqual(primaryToken.getBytes(StandardCharsets.UTF_8),
                secondaryToken.getBytes(StandardCharsets.UTF_8));
    }

    private boolean deadlineValid() {
        if (isBlank(deadlineRaw)) {
            return false;
        }
        try {
            // 必须带时区偏移/Z 的 ISO-8601，例如 2026-12-31T23:59:59Z 或 2026-12-31T23:59:59+08:00
            Instant deadline = OffsetDateTime.parse(deadlineRaw.trim()).toInstant();
            return Instant.now().isBefore(deadline);
        } catch (Exception e) {
            return false;
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
