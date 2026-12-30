package com.aitravel.modules.community.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 文章收藏关系（V9）。同点赞：物理删除以支持取消后再次收藏。
 */
@Data
@TableName("t_community_favorite")
public class CommunityFavorite {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long articleId;

    private Long userId;

    private LocalDateTime createTime;
}
