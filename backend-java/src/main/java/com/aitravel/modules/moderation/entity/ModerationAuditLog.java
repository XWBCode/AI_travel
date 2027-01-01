package com.aitravel.modules.moderation.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 只追加的社区审核记录（V11）。应用仅提供 INSERT/SELECT；数据库触发器拒绝 UPDATE/DELETE。 */
@Data
@TableName("t_moderation_audit_log")
public class ModerationAuditLog {

    public static final String ARTICLE_APPROVE = "ARTICLE_APPROVE";
    public static final String ARTICLE_REJECT = "ARTICLE_REJECT";
    public static final String ARTICLE_TAKEDOWN = "ARTICLE_TAKEDOWN";
    public static final String ARTICLE_RESTORE = "ARTICLE_RESTORE";
    public static final String COMMENT_APPROVE = "COMMENT_APPROVE";
    public static final String COMMENT_REMOVE = "COMMENT_REMOVE";
    public static final String COMMENT_RESTORE = "COMMENT_RESTORE";
    public static final String REPORT_DISMISS = "REPORT_DISMISS";
    public static final String REPORT_RESOLVE = "REPORT_RESOLVE";
    public static final String APPEAL_REVIEW = "APPEAL_REVIEW";

    public static final String TARGET_ARTICLE = "ARTICLE";
    public static final String TARGET_COMMENT = "COMMENT";
    public static final String TARGET_REPORT = "REPORT";
    public static final String TARGET_APPEAL = "APPEAL";

    @TableId(value = "id", type = IdType.INPUT)
    private Long id;
    private Long actorId;
    private String action;
    private String targetType;
    private Long targetId;
    private Long articleId;
    private Long targetUserId;
    private String reason;
    private String beforeStatus;
    private String afterStatus;
    private String detail;
    private String traceId;
    private LocalDateTime createTime;
}
