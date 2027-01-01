package com.aitravel.modules.moderation.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 社区举报（V11）。待处理期间同人同对象唯一（active_key），终态释放。任何对外 VO 不暴露 reporterId。 */
@Data
@TableName("t_community_report")
public class CommunityReport {

    public static final String TARGET_ARTICLE = "ARTICLE";
    public static final String TARGET_COMMENT = "COMMENT";

    public static final String PENDING = "PENDING";
    public static final String RESOLVED = "RESOLVED";
    public static final String DISMISSED = "DISMISSED";

    public static final String DECISION_DISMISS = "DISMISS";
    public static final String DECISION_REMOVE_COMMENT = "REMOVE_COMMENT";
    public static final String DECISION_TAKEDOWN_ARTICLE = "TAKEDOWN_ARTICLE";

    public static final String RISK_HIGH = "HIGH";
    public static final String RISK_MEDIUM = "MEDIUM";
    public static final String RISK_LOW = "LOW";

    public static final String REASON_ILLEGAL = "ILLEGAL";
    public static final String REASON_PORNOGRAPHY = "PORNOGRAPHY";
    public static final String REASON_VIOLENCE = "VIOLENCE";
    public static final String REASON_PRIVACY = "PRIVACY";
    public static final String REASON_FRAUD_AD = "FRAUD_AD";
    public static final String REASON_FALSE_INFO = "FALSE_INFO";
    public static final String REASON_INFRINGEMENT = "INFRINGEMENT";
    public static final String REASON_AI_LABEL_MISSING = "AI_LABEL_MISSING";
    public static final String REASON_OTHER = "OTHER";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long reporterId;
    private String targetType;
    private Long targetId;
    private Long articleId;
    private Long targetUserId;
    private String reasonCode;
    private String detail;
    private String riskLevel;
    private String status;
    private String decision;
    private String resolution;
    /** 待处理期间 reporterId:targetType:targetId；终态为 NULL */
    private String activeKey;
    private Long handledBy;
    private LocalDateTime handledAt;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
