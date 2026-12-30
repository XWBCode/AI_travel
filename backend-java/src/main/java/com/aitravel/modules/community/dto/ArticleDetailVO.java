package com.aitravel.modules.community.dto;

import lombok.Data;
import lombok.EqualsAndHashCode;

/** 社区文章详情；包含正文与当前用户可做的操作标记。 */
@Data
@EqualsAndHashCode(callSuper = true)
public class ArticleDetailVO extends ArticleSummaryVO {

    private String content;
    private Long planId;
    private boolean canEdit;
    private boolean canDelete;
    private boolean canModerate;
}
