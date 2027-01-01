package com.aitravel.modules.moderation.dto;

import lombok.Data;

import java.time.LocalDateTime;

/** 审核员处理台申诉视图：显示原处置/申诉理由/回避提示；不返回举报人身份。 */
@Data
public class AppealAdminVO {
    private Long id;
    private Long actionId;
    private Long articleId;
    private String targetType;
    private Long targetId;
    private String articleTitle;
    private String targetPreview;
    private String targetStatus;
    private Long targetAuthorId;
    private Long appellantId;
    private String appellantName;
    private String actionType;
    private String actionReason;
    private Long actionActorId;
    private String actionActorName;
    private LocalDateTime actionCreateTime;
    private String reason;
    private String status;
    private Long reviewerId;
    private String reviewerName;
    private String reviewNote;
    private LocalDateTime reviewedAt;
    private LocalDateTime createTime;
    private LocalDateTime appealDeadline;
    private Boolean canReview;
    private String reviewBlockedReason;
}
