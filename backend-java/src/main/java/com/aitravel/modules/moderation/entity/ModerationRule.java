package com.aitravel.modules.moderation.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 版本化辅助规则（V12）。关键词/正则只做辅助识别与评论高风险转待审，不能单独成为终局处罚依据。 */
@Data
@TableName("t_moderation_rule")
public class ModerationRule {

    public static final String PATTERN_KEYWORD = "KEYWORD";
    public static final String PATTERN_REGEX = "REGEX";
    public static final String ACTION_HOLD = "HOLD";
    public static final String ACTION_FLAG = "FLAG";
    public static final String SEVERITY_HIGH = "HIGH";
    public static final String SEVERITY_MEDIUM = "MEDIUM";
    public static final String SEVERITY_LOW = "LOW";

    @TableId(type = IdType.INPUT)
    private Long id;
    private String rulesetVersion;
    private String code;
    private String name;
    private String category;
    private String severity;
    private String actionHint;
    private String patternType;
    private String pattern;
    private Integer caseInsensitive;
    private String description;
    private Integer enabled;
    private LocalDateTime createTime;
}
