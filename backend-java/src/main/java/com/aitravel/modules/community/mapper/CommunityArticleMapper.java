package com.aitravel.modules.community.mapper;

import com.aitravel.modules.community.entity.CommunityArticle;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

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

    /** 审核/处置上下文读取：包含已逻辑删除行，避免举报/申诉处理时看不到原内容。仅限治理服务使用。 */
    @Select("SELECT * FROM t_community_article WHERE id = #{id}")
    CommunityArticle selectRawById(@Param("id") Long id);

    /** 条件下架（仅 PUBLISHED 且未删除），返回 1 表示本次处置生效。 */
    @Update("UPDATE t_community_article SET status = 'ARCHIVED', reject_reason = #{reason}, " +
            "reviewed_at = #{now}, reviewed_by = #{actorId}, update_time = #{now} " +
            "WHERE id = #{id} AND deleted = 0 AND status = 'PUBLISHED'")
    int takedownIfPublished(@Param("id") Long id, @Param("actorId") Long actorId,
                            @Param("reason") String reason, @Param("now") LocalDateTime now);

    /** 申诉撤销下架：仅 ARCHIVED 且未删除可恢复为 PUBLISHED。 */
    @Update("UPDATE t_community_article SET status = 'PUBLISHED', reject_reason = NULL, update_time = #{now} " +
            "WHERE id = #{id} AND deleted = 0 AND status = 'ARCHIVED'")
    int restoreArchivedToPublished(@Param("id") Long id, @Param("now") LocalDateTime now);
}
