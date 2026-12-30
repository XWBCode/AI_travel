package com.aitravel.modules.community.dto;

import lombok.Data;

/** 当前用户对文章的点赞/收藏状态与最新计数。 */
@Data
public class ReactionVO {

    private boolean liked;
    private boolean favorited;
    private int likeCount;
    private int favoriteCount;
}
