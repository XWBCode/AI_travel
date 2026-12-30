package com.aitravel.modules.community.mapper;

import com.aitravel.modules.community.entity.CommunityArticle;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

public interface CommunityArticleMapper extends BaseMapper<CommunityArticle> {

    /**
     * 计数器在同一事务内原子增减，且不修改 update_time（阅读/点赞不应把文章顶到「最近更新」前面）。
     * GREATEST 防止异常重试把计数减成负数。
     */
    @Update("UPDATE t_community_article SET like_count = GREATEST(like_count + #{delta}, 0), " +
            "update_time = update_time WHERE id = #{id} AND deleted = 0")
    int changeLikeCount(@Param("id") Long id, @Param("delta") int delta);

    @Update("UPDATE t_community_article SET favorite_count = GREATEST(favorite_count + #{delta}, 0), " +
            "update_time = update_time WHERE id = #{id} AND deleted = 0")
    int changeFavoriteCount(@Param("id") Long id, @Param("delta") int delta);

    @Update("UPDATE t_community_article SET comment_count = GREATEST(comment_count + #{delta}, 0), " +
            "update_time = update_time WHERE id = #{id} AND deleted = 0")
    int changeCommentCount(@Param("id") Long id, @Param("delta") int delta);

    @Update("UPDATE t_community_article SET view_count = view_count + 1, update_time = update_time " +
            "WHERE id = #{id} AND deleted = 0 AND status = 'PUBLISHED'")
    int incrementViewCount(@Param("id") Long id);
}
