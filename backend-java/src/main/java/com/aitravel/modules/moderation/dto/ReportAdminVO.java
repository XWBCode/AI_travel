package com.aitravel.modules.moderation.dto;

import lombok.Data;

import java.time.LocalDateTime;

/** 审核员处理台举报视图：包含目标上下文与回避/可处置提示；绝不返回举报人身份。 */
@Data
public class ReportAdminVO {
    private Long id;
    private String targetType;
    private Long targetId;
    private Long articleId;
    private String articleTitle;
    private String targetPreview;
    private Long targetAuthorId;
    private String targetAuthorName;
    private String targetStatus;
    private Boolean targetDeleted;
    private Boolean targetActionable;
    private String reasonCode;
    private String detail;
    private String riskLevel;
    private String status;
    private String decision;
    private String resolution;
    private Long handledBy;
    private String handledByName;
    private String handleBlockedReason;
    private LocalDateTime createTime;
    private LocalDateTime handledAt;
}
