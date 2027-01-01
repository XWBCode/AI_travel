package com.aitravel.modules.moderation.dto;

import lombok.Data;

import java.time.LocalDateTime;

/** 审核记录视图（审核员/管理员）。 */
@Data
public class ModerationAuditVO {
    private Long id;
    private Long actorId;
    private String actorName;
    private String action;
    private String targetType;
    private Long targetId;
    private Long articleId;
    private Long targetUserId;
    private String targetUserName;
    private String reason;
    private String beforeStatus;
    private String afterStatus;
    private String detail;
    private String traceId;
    private LocalDateTime createTime;
}
