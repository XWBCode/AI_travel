package com.aitravel.modules.governance.service;

import com.aitravel.common.api.ErrorCode;
import com.aitravel.common.api.PageResult;
import com.aitravel.common.exception.BizException;
import com.aitravel.common.web.CurrentUser;
import com.aitravel.modules.governance.dto.AcceptInviteRequest;
import com.aitravel.modules.governance.dto.RoleChangeRequest;
import com.aitravel.modules.governance.dto.RoleChangeVO;
import com.aitravel.modules.governance.dto.RoleReviewRequest;
import com.aitravel.modules.governance.entity.AdminRoleChange;
import com.aitravel.modules.governance.mapper.AdminRoleChangeMapper;
import com.aitravel.modules.user.entity.User;
import com.aitravel.modules.user.mapper.UserMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 管理员角色治理：邀请/双人复核/撤权/审计。
 *
 * <p>规则（PM 已批准）：角色以每次请求刚查库的主体为准；同一目标只允许一条活跃申请；
 * 复核人必须不同于发起人和目标；撤一名 ADMIN 至少需要 3 名有效 ADMIN；撤权同事务
 * role→USER + token_version+1 + 审计；授权提升不递增版本。所有成功状态变化同事务写审计。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminGovernanceService {

    private static final Set<String> GRANTABLE = Set.of("COMMUNITY_MODERATOR", "ADMIN");
    private static final Set<String> REVIEWABLE = Set.of("COMMUNITY_MODERATOR", "ADMIN");
    private static final long MAX_PAGE_SIZE = 50;
    private static final int INVITE_EXPIRY_HOURS = 24;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final AdminRoleChangeMapper changeMapper;
    private final UserMapper userMapper;
    private final AdminAuditService auditService;
    private final PasswordEncoder passwordEncoder;

    // ---------------- 发起 ----------------

    @Transactional(rollbackFor = Exception.class)
    public RoleChangeVO create(RoleChangeRequest req) {
        User actor = requireAdmin();
        String action = req.getAction() == null ? "" : req.getAction().trim().toUpperCase();
        if (!AdminRoleChange.GRANT.equals(action) && !AdminRoleChange.REVOKE.equals(action)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "action 只能是 GRANT 或 REVOKE");
        }
        String username = req.getUsername() == null ? "" : req.getUsername().trim();
        if (username.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "目标用户名不能为空");
        }
        // 固定锁顺序：先目标用户，再角色申请（与复核/接受一致）
        User target = userMapper.selectByUsernameForUpdate(username);
        if (target == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "目标用户不存在");
        }
        if (target.getStatus() == null || target.getStatus() != 0) {
            throw new BizException(ErrorCode.BAD_REQUEST, "目标用户不可用");
        }
        if (Objects.equals(target.getId(), actor.getId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "不能对自己发起角色变更");
        }
        String targetRole = upper(target.getRole());
        String requestedRole;
        if (AdminRoleChange.GRANT.equals(action)) {
            requestedRole = upper(req.getRole());
            if (!GRANTABLE.contains(requestedRole)) {
                throw new BizException(ErrorCode.BAD_REQUEST, "可授予角色只能是 COMMUNITY_MODERATOR 或 ADMIN");
            }
            if (!"USER".equals(targetRole)) {
                throw new BizException(ErrorCode.ADMIN_ROLE_REQUEST_STATE_INVALID,
                        "目标当前不是普通用户，不能重复授予（如需变更请先撤权）");
            }
        } else {
            if (!REVIEWABLE.contains(targetRole)) {
                throw new BizException(ErrorCode.ADMIN_ROLE_REQUEST_STATE_INVALID,
                        "目标当前没有可撤销的管理角色");
            }
            // 撤权三方分离：目标 ADMIN 时发起人+复核人还需 2 名其他有效 ADMIN；目标审核员需 2 名有效 ADMIN
            long requiredAdmins = "ADMIN".equals(targetRole) ? 3 : 2;
            if (userMapper.countActiveAdmins() < requiredAdmins) {
                throw new BizException(ErrorCode.ADMIN_INSUFFICIENT_REVIEWERS);
            }
            requestedRole = targetRole;
        }
        Long activeCount = changeMapper.selectCount(Wrappers.<AdminRoleChange>lambdaQuery()
                .eq(AdminRoleChange::getActiveKey, String.valueOf(target.getId())));
        if (activeCount != null && activeCount > 0) {
            throw new BizException(ErrorCode.ADMIN_ROLE_REQUEST_ACTIVE);
        }

        LocalDateTime now = LocalDateTime.now();
        AdminRoleChange change = new AdminRoleChange();
        change.setAction(action);
        change.setRole(requestedRole);
        change.setTargetUserId(target.getId());
        change.setInitiatorId(actor.getId());
        change.setStatus(AdminRoleChange.PENDING);
        change.setActiveKey(String.valueOf(target.getId()));
        change.setExpiresAt(now.plusHours(INVITE_EXPIRY_HOURS));
        change.setCreateTime(now);
        change.setUpdateTime(now);
        String inviteCode = null;
        if (AdminRoleChange.GRANT.equals(action)) {
            inviteCode = newInviteCode();
            change.setTokenHash(sha256Hex(inviteCode));
        }
        try {
            changeMapper.insert(change);
        } catch (DuplicateKeyException e) {
            throw new BizException(ErrorCode.ADMIN_ROLE_REQUEST_ACTIVE);
        }
        String reason = sanitizeReason(req.getReason());
        String detail = action + " " + requestedRole + (reason == null ? "" : "；原因：" + reason);
        auditService.append(new AdminAuditService.AuditEntry(
                actor.getId(), null, target.getId(), "ROLE_CHANGE_CREATE", requestedRole, "PENDING",
                detail, null));
        log.info("角色申请创建 id={} action={} targetUserId={} initiatorId={}",
                change.getId(), action, target.getId(), actor.getId());
        RoleChangeVO vo = toVO(change, Map.of(target.getId(), target, actor.getId(), actor));
        vo.setInviteCode(inviteCode);
        return vo;
    }

    // ---------------- 列表 ----------------

    @Transactional(readOnly = true)
    public PageResult<RoleChangeVO> list(long page, long size, String status) {
        requireAdmin();
        long safePage = Math.max(page, 1);
        long safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        var query = Wrappers.<AdminRoleChange>lambdaQuery();
        if (status != null && !status.isBlank()) {
            String normalized = status.trim().toUpperCase();
            if (!Set.of(AdminRoleChange.PENDING, AdminRoleChange.APPROVED, AdminRoleChange.COMPLETED,
                    AdminRoleChange.REJECTED, AdminRoleChange.EXPIRED).contains(normalized)) {
                throw new BizException(ErrorCode.BAD_REQUEST, "申请状态不合法");
            }
            query.eq(AdminRoleChange::getStatus, normalized);
        }
        query.orderByDesc(AdminRoleChange::getCreateTime).orderByDesc(AdminRoleChange::getId);
        IPage<AdminRoleChange> result = changeMapper.selectPage(new Page<>(safePage, safeSize), query);
        Map<Long, User> users = loadUsers(result.getRecords());
        List<RoleChangeVO> vos = result.getRecords().stream().map(c -> toVO(c, users)).toList();
        return PageResult.of(vos, result.getTotal(), safePage, safeSize);
    }

    // ---------------- 复核 ----------------

    @Transactional(rollbackFor = Exception.class)
    public RoleChangeVO review(Long id, RoleReviewRequest req) {
        User reviewer = requireAdmin();
        String decision = req.getDecision() == null ? "" : req.getDecision().trim().toUpperCase();
        if (!"APPROVE".equals(decision) && !"REJECT".equals(decision)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "decision 只能是 APPROVE 或 REJECT");
        }
        String reason = sanitizeReason(req.getReason());
        if ("REJECT".equals(decision) && (reason == null || reason.isEmpty())) {
            throw new BizException(ErrorCode.BAD_REQUEST, "驳回时必须填写原因");
        }
        // 读取目标 ID（不可变），固定锁顺序：目标用户 → 角色申请
        AdminRoleChange snapshot = changeMapper.selectById(id);
        if (snapshot == null) {
            throw new BizException(ErrorCode.ADMIN_ROLE_REQUEST_NOT_FOUND);
        }
        User target = userMapper.selectByIdForUpdate(snapshot.getTargetUserId());
        AdminRoleChange change = changeMapper.lockById(id);
        if (change == null) {
            throw new BizException(ErrorCode.ADMIN_ROLE_REQUEST_NOT_FOUND);
        }
        if (!AdminRoleChange.PENDING.equals(change.getStatus())) {
            throw new BizException(ErrorCode.ADMIN_ROLE_REQUEST_STATE_INVALID);
        }
        LocalDateTime now = LocalDateTime.now();
        if (now.isAfter(change.getExpiresAt())) {
            throw new BizException(ErrorCode.ADMIN_ROLE_REQUEST_STATE_INVALID, "申请已过期");
        }
        if (Objects.equals(reviewer.getId(), change.getInitiatorId())
                || Objects.equals(reviewer.getId(), change.getTargetUserId())) {
            throw new BizException(ErrorCode.ADMIN_REVIEWER_CONFLICT);
        }
        requireInitiatorStillAdmin(change.getInitiatorId());
        if (target == null || target.getStatus() == null || target.getStatus() != 0) {
            throw new BizException(ErrorCode.ADMIN_ROLE_REQUEST_STATE_INVALID, "目标用户不可用");
        }
        String targetRole = upper(target.getRole());
        if (AdminRoleChange.GRANT.equals(change.getAction())) {
            if (!"USER".equals(targetRole)) {
                throw new BizException(ErrorCode.ADMIN_ROLE_REQUEST_STATE_INVALID,
                        "目标角色已变化，申请失效");
            }
        } else if (!Objects.equals(targetRole, change.getRole()) || !REVIEWABLE.contains(targetRole)) {
            throw new BizException(ErrorCode.ADMIN_ROLE_REQUEST_STATE_INVALID,
                    "目标角色已变化，申请失效");
        }

        if ("REJECT".equals(decision)) {
            change.setStatus(AdminRoleChange.REJECTED);
            change.setReviewerId(reviewer.getId());
            change.setDecidedAt(now);
            change.setReviewReason(reason);
            change.setActiveKey(null);
            change.setUpdateTime(now);
            updateChange(change, AdminRoleChange.PENDING);
            auditService.append(new AdminAuditService.AuditEntry(
                    reviewer.getId(), reviewer.getId(), change.getTargetUserId(), "ROLE_CHANGE_REVIEW",
                    change.getRole(), "REJECTED", "REJECT " + change.getAction()
                    + (reason == null ? "" : "；原因：" + reason), null));
            return toVO(change, loadUsers(List.of(change)));
        }

        if (AdminRoleChange.REVOKE.equals(change.getAction())) {
            // 复核时再次校验人数：ADMIN 目标需≥3有效ADMIN；审核员目标需≥2有效ADMIN
            long requiredAdmins = "ADMIN".equals(targetRole) ? 3 : 2;
            if (userMapper.countActiveAdmins() < requiredAdmins) {
                throw new BizException(ErrorCode.ADMIN_INSUFFICIENT_REVIEWERS);
            }
            // 撤权：条件更新目标角色，同时 token_version+1，旧 JWT 下一请求即 401
            int demoted = userMapper.update(null, Wrappers.<User>lambdaUpdate()
                    .eq(User::getId, target.getId())
                    .eq(User::getRole, targetRole)
                    .eq(User::getStatus, 0)
                    .set(User::getRole, "USER")
                    .setSql("token_version = token_version + 1"));
            if (demoted != 1) {
                throw new BizException(ErrorCode.ADMIN_ROLE_REQUEST_STATE_INVALID,
                        "目标角色并发变化，撤权失败");
            }
            change.setStatus(AdminRoleChange.COMPLETED);
            change.setReviewerId(reviewer.getId());
            change.setDecidedAt(now);
            change.setCompletedAt(now);
            change.setReviewReason(reason);
            change.setActiveKey(null);
            change.setUpdateTime(now);
            updateChange(change, AdminRoleChange.PENDING);
            auditService.append(new AdminAuditService.AuditEntry(
                    reviewer.getId(), reviewer.getId(), change.getTargetUserId(), "ROLE_CHANGE_REVIEW",
                    change.getRole(), "APPROVED", "REVOKE 复核通过"
                    + (reason == null ? "" : "；备注：" + reason), null));
            auditService.append(new AdminAuditService.AuditEntry(
                    reviewer.getId(), reviewer.getId(), change.getTargetUserId(), "ROLE_CHANGE_REVOKE",
                    change.getRole(), "SUCCESS", "角色→USER，token_version+1，旧 JWT 立即失效", null));
        } else {
            change.setStatus(AdminRoleChange.APPROVED);
            change.setReviewerId(reviewer.getId());
            change.setDecidedAt(now);
            change.setReviewReason(reason);
            change.setUpdateTime(now);
            updateChange(change, AdminRoleChange.PENDING);
            auditService.append(new AdminAuditService.AuditEntry(
                    reviewer.getId(), reviewer.getId(), change.getTargetUserId(), "ROLE_CHANGE_REVIEW",
                    change.getRole(), "APPROVED", "GRANT 复核通过，等待目标本人邀请码+密码接受"
                    + (reason == null ? "" : "；备注：" + reason), null));
        }
        log.info("角色申请复核 id={} decision={} reviewerId={}", change.getId(), decision, reviewer.getId());
        return toVO(change, loadUsers(List.of(change)));
    }

    // ---------------- 接受邀请 ----------------

    @Transactional(rollbackFor = Exception.class)
    public RoleChangeVO accept(AcceptInviteRequest req) {
        User current = CurrentUser.requireUser();
        if (current.getStatus() == null || current.getStatus() != 0) {
            throw new BizException(ErrorCode.TOKEN_INVALID);
        }
        String code = req.getCode() == null ? "" : req.getCode().trim();
        if (code.isEmpty()) {
            throw new BizException(ErrorCode.ADMIN_INVITE_INVALID);
        }
        String hash = sha256Hex(code);
        // 固定锁顺序：先当前目标用户，再邀请申请
        User lockedUser = userMapper.selectByIdForUpdate(current.getId());
        AdminRoleChange change = changeMapper.lockByTokenHash(hash);
        if (change == null || !AdminRoleChange.GRANT.equals(change.getAction())) {
            throw new BizException(ErrorCode.ADMIN_INVITE_INVALID);
        }
        if (!Objects.equals(change.getTargetUserId(), current.getId())) {
            throw new BizException(ErrorCode.ADMIN_INVITE_INVALID);
        }
        if (!AdminRoleChange.APPROVED.equals(change.getStatus())) {
            throw new BizException(ErrorCode.ADMIN_ROLE_REQUEST_STATE_INVALID);
        }
        LocalDateTime now = LocalDateTime.now();
        if (now.isAfter(change.getExpiresAt())) {
            throw new BizException(ErrorCode.ADMIN_ROLE_REQUEST_STATE_INVALID, "邀请已过期");
        }
        if (lockedUser == null || lockedUser.getStatus() == null || lockedUser.getStatus() != 0) {
            throw new BizException(ErrorCode.TOKEN_INVALID);
        }
        if (req.getPassword() == null
                || !passwordEncoder.matches(req.getPassword(), lockedUser.getPasswordHash())) {
            throw new BizException(ErrorCode.FORBIDDEN, "当前密码验证失败");
        }
        if (!"USER".equalsIgnoreCase(lockedUser.getRole())) {
            throw new BizException(ErrorCode.ADMIN_ROLE_REQUEST_STATE_INVALID,
                    "目标当前角色已变化，邀请失效");
        }
        int updated = userMapper.update(null, Wrappers.<User>lambdaUpdate()
                .eq(User::getId, lockedUser.getId())
                .eq(User::getRole, "USER")
                .eq(User::getStatus, 0)
                .set(User::getRole, change.getRole()));
        if (updated != 1) {
            throw new BizException(ErrorCode.ADMIN_ROLE_REQUEST_STATE_INVALID,
                    "目标角色并发变化，接受邀请失败");
        }
        change.setStatus(AdminRoleChange.COMPLETED);
        change.setCompletedAt(now);
        change.setActiveKey(null);
        change.setUpdateTime(now);
        updateChange(change, AdminRoleChange.APPROVED);
        auditService.append(new AdminAuditService.AuditEntry(
                lockedUser.getId(), change.getReviewerId(), lockedUser.getId(), "ROLE_CHANGE_ACCEPT",
                change.getRole(), "SUCCESS", "目标本人凭邀请码+当前密码接受，角色生效（未递增 token_version）",
                null));
        log.info("角色邀请接受 id={} targetUserId={} role={}",
                change.getId(), lockedUser.getId(), change.getRole());
        return toVO(change, loadUsers(List.of(change)));
    }

    private void updateChange(AdminRoleChange change, String expectedStatus) {
        // active_key 需要显式置 NULL；MyBatis-Plus 默认更新会忽略 null 字段
        int updated = changeMapper.update(null, Wrappers.<AdminRoleChange>lambdaUpdate()
                .eq(AdminRoleChange::getId, change.getId())
                .eq(AdminRoleChange::getStatus, expectedStatus)
                .set(AdminRoleChange::getStatus, change.getStatus())
                .set(AdminRoleChange::getReviewerId, change.getReviewerId())
                .set(AdminRoleChange::getActiveKey, change.getActiveKey())
                .set(AdminRoleChange::getReviewReason, change.getReviewReason())
                .set(AdminRoleChange::getDecidedAt, change.getDecidedAt())
                .set(AdminRoleChange::getCompletedAt, change.getCompletedAt())
                .set(AdminRoleChange::getUpdateTime, change.getUpdateTime()));
        if (updated != 1) {
            throw new BizException(ErrorCode.ADMIN_ROLE_REQUEST_STATE_INVALID,
                    "角色申请状态已变化");
        }
    }

    private User requireAdmin() {
        User current = CurrentUser.requireUser();
        if (current.getStatus() == null || current.getStatus() != 0
                || !"ADMIN".equalsIgnoreCase(current.getRole())) {
            throw new BizException(ErrorCode.FORBIDDEN, "需要管理员权限");
        }
        return current;
    }

    private void requireInitiatorStillAdmin(Long initiatorId) {
        User initiator = userMapper.selectById(initiatorId);
        if (initiator == null || initiator.getStatus() == null || initiator.getStatus() != 0
                || !"ADMIN".equalsIgnoreCase(initiator.getRole())) {
            throw new BizException(ErrorCode.ADMIN_ROLE_REQUEST_STATE_INVALID,
                    "发起人已不是有效管理员，申请失效");
        }
    }

    private Map<Long, User> loadUsers(List<AdminRoleChange> changes) {
        Set<Long> ids = new HashSet<>();
        for (AdminRoleChange c : changes) {
            if (c.getTargetUserId() != null) ids.add(c.getTargetUserId());
            if (c.getInitiatorId() != null) ids.add(c.getInitiatorId());
            if (c.getReviewerId() != null) ids.add(c.getReviewerId());
        }
        Map<Long, User> result = new HashMap<>();
        if (!ids.isEmpty()) {
            for (User u : userMapper.selectBatchIds(ids)) {
                result.put(u.getId(), u);
            }
        }
        return result;
    }

    private RoleChangeVO toVO(AdminRoleChange c, Map<Long, User> users) {
        RoleChangeVO vo = new RoleChangeVO();
        vo.setId(c.getId());
        vo.setAction(c.getAction());
        vo.setRole(c.getRole());
        vo.setTargetUserId(c.getTargetUserId());
        User target = users.get(c.getTargetUserId());
        if (target != null) {
            vo.setTargetUsername(target.getUsername());
            vo.setTargetName(displayName(target));
        }
        vo.setInitiatorId(c.getInitiatorId());
        User initiator = users.get(c.getInitiatorId());
        vo.setInitiatorName(initiator == null ? null : displayName(initiator));
        vo.setReviewerId(c.getReviewerId());
        User reviewer = c.getReviewerId() == null ? null : users.get(c.getReviewerId());
        vo.setReviewerName(reviewer == null ? null : displayName(reviewer));
        vo.setStatus(c.getStatus());
        vo.setExpiresAt(c.getExpiresAt());
        vo.setReviewReason(c.getReviewReason());
        vo.setDecidedAt(c.getDecidedAt());
        vo.setCompletedAt(c.getCompletedAt());
        vo.setCreateTime(c.getCreateTime());
        return vo;
    }

    private String displayName(User user) {
        if (user.getNickname() != null && !user.getNickname().isBlank()) {
            return user.getNickname();
        }
        return user.getUsername();
    }

    private String sanitizeReason(String reason) {
        if (reason == null) {
            return null;
        }
        String s = reason.trim();
        if (s.isEmpty()) {
            return null;
        }
        s = s.replace("\r\n", "\n").replace('\r', '\n').replace("\u0000", "");
        return s.length() > 300 ? s.substring(0, 300) : s;
    }

    private String upper(String value) {
        return value == null ? "" : value.trim().toUpperCase();
    }

    private String newInviteCode() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return java.util.HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("invite hash failed", e);
        }
    }
}
