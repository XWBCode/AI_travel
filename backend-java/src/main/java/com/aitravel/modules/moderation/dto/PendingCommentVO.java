package com.aitravel.modules.moderation.dto;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/** 待人工复核评论视图：含完整内容、规则命中与回避提示；不包含规则原始正则。 */
@Data
public class PendingCommentVO {
    private Long id;
    private Long articleId;
    private String articleTitle;
    private Long authorId;
    private String authorName;
    private String content;
    private String status;
    private String rejectReason;
    private LocalDateTime createTime;
    private LocalDateTime reviewedAt;
    private String riskLevel;
    private String ruleVersion;
    private List<ModerationHitVO> hits;
    private Boolean canReview;
    private String reviewBlockedReason;
}
