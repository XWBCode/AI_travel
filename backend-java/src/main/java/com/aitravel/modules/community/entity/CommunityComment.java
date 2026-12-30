package com.aitravel.modules.community.entity;

import com.aitravel.common.mybatis.BaseEntity;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 社区评论（V9）。纯文本，不渲染 HTML/Markdown。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_community_comment")
public class CommunityComment extends BaseEntity {

    private Long articleId;

    private Long userId;

    private String content;
}
