package com.aitravel.modules.moderation.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 内容处置记录（V11）：文章下架 / 评论被他人移除；申诉的唯一标的。 */
@Data
@TableName("t_moderation_action")
public class ModerationAction {

    public static final String ARTICLE_TAKEDOWN = "ARTICLE_TAKEDOWN";
    public static final String COMMENT_REMOVE = "COMMENT_REMOVE";

    public static final String ORIGIN_DIRECT = "DIRECT";
    public static final String ORIGIN_REPORT = "REPORT";
    /** 人工驳回待审评论（S2-4）；处置记录来源 SCAN */
    public static final String ORIGIN_SCAN = "SCAN";

    public static final String BEFORE_PENDING = "PENDING";
    public static final String BEFORE_PUBLISHED = "PUBLISHED";
    public static final String AFTER_ARCHIVED = "ARCHIVED";
    public static final String BEFORE_VISIBLE = "VISIBLE";
    public static final String AFTER_REMOVED = "REMOVED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String actionType;
    private String targetType;
    private Long targetId;
    private Long articleId;
    /** 被处置内容作者（唯一可申诉人） */
    private Long targetUserId;
    /** 原处置人（申诉复核须回避） */
    private Long actorId;
    private String origin;
    private Long reportId;
    private String reason;
    private String beforeStatus;
    private String afterStatus;
    private Integer appealable;
    private LocalDateTime appealDeadline;
    private LocalDateTime createTime;
}
