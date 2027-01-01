package com.aitravel.modules.community.entity;

import com.aitravel.common.mybatis.BaseEntity;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 社区文章（V9）。
 *
 * <p>正文存 Markdown 原文；状态机与可见性规则见 docs/design/13-社区模块-设计.md。
 * 计数字段是展示缓存，是否公开始终由 {@code status + deleted} 决定。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_community_article")
public class CommunityArticle extends BaseEntity {

    public static final String DRAFT = "DRAFT";
    public static final String PENDING = "PENDING";
    public static final String PUBLISHED = "PUBLISHED";
    public static final String REJECTED = "REJECTED";
    public static final String ARCHIVED = "ARCHIVED";

    private Long userId;

    /** 来源行程；仅由「已完成行程生成游记」时写入 */
    private Long planId;

    private String title;

    private String summary;

    private String content;

    private String category;

    private String destination;

    private Integer days;

    /** 逗号分隔标签（规范化后最多 5 个） */
    private String tags;

    /** 1=由 AI 根据已完成行程自动整理 */
    private Integer aiGenerated;

    /** 1=账号注销冷静期中，公开不可见（S4-1） */
    private Integer pendingDeletion;

    private String status;

    private String rejectReason;

    private Integer viewCount;

    private Integer likeCount;

    private Integer favoriteCount;

    private Integer commentCount;

    private LocalDateTime submittedAt;

    private LocalDateTime reviewedAt;

    private Long reviewedBy;

    private LocalDateTime publishedAt;
}
