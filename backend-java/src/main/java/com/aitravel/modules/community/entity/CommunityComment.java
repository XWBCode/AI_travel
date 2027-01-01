package com.aitravel.modules.community.entity;

import com.aitravel.common.mybatis.BaseEntity;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 社区评论（V9）。纯文本，不渲染 HTML/Markdown。
 * V12 增加辅助审核状态：只有 PUBLISHED 公开并计入文章评论数。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_community_comment")
public class CommunityComment extends BaseEntity {

    public static final String PENDING = "PENDING";
    public static final String PUBLISHED = "PUBLISHED";
    public static final String REJECTED = "REJECTED";

    private Long articleId;

    private Long userId;

    private String content;

    /** 1=账号注销冷静期中，公开不可见（S4-1） */
    private Integer pendingDeletion;

    /** PUBLISHED / PENDING（命中 HOLD 规则转人工复核）/ REJECTED（人工驳回） */
    private String status;

    private String rejectReason;

    private Long reviewedBy;

    private LocalDateTime reviewedAt;
}
