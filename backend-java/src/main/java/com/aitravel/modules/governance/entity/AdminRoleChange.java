package com.aitravel.modules.governance.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 管理员角色申请：GRANT / REVOKE 统一走发起 + 另一 ADMIN 复核 + 审计。 */
@Data
@TableName("t_admin_role_change")
public class AdminRoleChange {

    public static final String GRANT = "GRANT";
    public static final String REVOKE = "REVOKE";

    public static final String PENDING = "PENDING_REVIEW";
    public static final String APPROVED = "APPROVED";
    public static final String COMPLETED = "COMPLETED";
    public static final String REJECTED = "REJECTED";
    public static final String EXPIRED = "EXPIRED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String action;
    private String role;
    private Long targetUserId;
    private Long initiatorId;
    private Long reviewerId;
    private String status;
    /** 仅存邀请码 SHA-256，绝不存明文 */
    private String tokenHash;
    /** 活跃期间 = target_user_id；终态为 NULL，唯一键限制同目标只有一条活跃申请 */
    private String activeKey;
    private LocalDateTime expiresAt;
    private String reviewReason;
    private LocalDateTime decidedAt;
    private LocalDateTime completedAt;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
