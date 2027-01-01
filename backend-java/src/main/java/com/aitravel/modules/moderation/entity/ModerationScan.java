package com.aitravel.modules.moderation.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 辅助扫描记录（V12）：每次文章提交/评论创建一条；非不可变审计，关键处置另写审核记录。 */
@Data
@TableName("t_moderation_scan")
public class ModerationScan {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String targetType;
    private Long targetId;
    private Long articleId;
    private Long authorId;
    private String rulesetVersion;
    private String riskLevel;
    private Integer hold;
    private Integer hitCount;
    private String hitsJson;
    private LocalDateTime createTime;
}
