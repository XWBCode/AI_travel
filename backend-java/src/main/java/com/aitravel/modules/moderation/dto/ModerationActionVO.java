package com.aitravel.modules.moderation.dto;

import lombok.Data;

import java.time.LocalDateTime;

/** 可申诉处置视图（被处置内容作者）。 */
@Data
public class ModerationActionVO {
    private Long id;
    private String actionType;
    private String targetType;
    private Long targetId;
    private Long articleId;
    private String articleTitle;
    private String targetPreview;
    private String targetAuthorName;
    private String reason;
    private LocalDateTime createTime;
    private LocalDateTime appealDeadline;
}
