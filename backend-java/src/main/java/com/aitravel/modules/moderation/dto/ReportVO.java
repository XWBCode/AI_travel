package com.aitravel.modules.moderation.dto;

import lombok.Data;

import java.time.LocalDateTime;

/** 用户侧「我的举报」视图：不返回举报人 ID/姓名，也不返回处理人 ID/姓名。 */
@Data
public class ReportVO {
    private Long id;
    private String targetType;
    private Long targetId;
    private Long articleId;
    private String articleTitle;
    private String targetPreview;
    private String targetAuthorName;
    private String reasonCode;
    private String detail;
    private String riskLevel;
    private String status;
    private String decision;
    private String resolution;
    private LocalDateTime createTime;
    private LocalDateTime handledAt;
}
