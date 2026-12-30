package com.aitravel.modules.governance.dto;

import lombok.Data;

import java.time.LocalDateTime;

/** 角色申请视图：绝不包含 token_hash；inviteCode 仅在发起 GRANT 的成功响应中出现一次。 */
@Data
public class RoleChangeVO {

    private Long id;
    private String action;
    private String role;
    private Long targetUserId;
    private String targetUsername;
    private String targetName;
    private Long initiatorId;
    private String initiatorName;
    private Long reviewerId;
    private String reviewerName;
    private String status;
    private LocalDateTime expiresAt;
    private String reviewReason;
    private LocalDateTime decidedAt;
    private LocalDateTime completedAt;
    private LocalDateTime createTime;
    /** 仅创建 GRANT 的响应有值；列表/复核/接受响应永远不返回。 */
    private String inviteCode;
}
