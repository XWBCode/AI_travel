package com.aitravel.modules.community.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 文章点赞关系（V9）。
 *
 * <p>不继承 BaseEntity / 不使用逻辑删除：取消点赞需要物理移除，
 * 否则「取消后再点赞」会撞上唯一索引 (article_id, user_id)。
 */
@Data
@TableName("t_community_like")
public class CommunityLike {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long articleId;

    private Long userId;

    private LocalDateTime createTime;
}
