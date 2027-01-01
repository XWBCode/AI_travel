package com.aitravel.modules.moderation.dto;

import lombok.Data;

import java.time.LocalDateTime;

/** 用户侧「我的申诉」视图：不返回复核人/原处置人身份，仅返回复核结果与说明。 */
@Data
public class CommunityAppealVO {
    private Long id;
    private Long actionId;
    private Long articleId;
    private String targetType;
    private Long targetId;
    private String articleTitle;
    private String targetPreview;
    private String actionType;
    private String actionReason;
    private String reason;
    private String status;
    private String reviewNote;
    private LocalDateTime reviewedAt;
    private LocalDateTime createTime;
    private LocalDateTime appealDeadline;
}
