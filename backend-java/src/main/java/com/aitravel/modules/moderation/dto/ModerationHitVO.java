package com.aitravel.modules.moderation.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 一条辅助规则命中（解释：规则名称/版本/级别/命中片段；不返回原始正则）。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ModerationHitVO {
    private String code;
    private String name;
    private String category;
    private String severity;
    private String actionHint;
    private String ruleVersion;
    private String evidence;
}
