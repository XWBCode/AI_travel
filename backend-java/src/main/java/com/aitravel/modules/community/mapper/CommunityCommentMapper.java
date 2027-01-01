package com.aitravel.modules.community.mapper;

import com.aitravel.modules.community.entity.CommunityComment;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

public interface CommunityCommentMapper extends BaseMapper<CommunityComment> {

    /** 审核/处置上下文读取：包含已逻辑删除行。仅限治理服务使用。 */
    @Select("SELECT * FROM t_community_comment WHERE id = #{id}")
    CommunityComment selectRawById(@Param("id") Long id);

    /** 条件逻辑删除（仅未删除评论），返回 1 表示本次删除生效；用于避免并发重复扣减计数。 */
    @Update("UPDATE t_community_comment SET deleted = 1, update_time = #{now} " +
            "WHERE id = #{id} AND deleted = 0")
    int softDeleteById(@Param("id") Long id, @Param("now") LocalDateTime now);

    /** 人工通过待审评论：仅未删除且 PENDING 可发布；条件更新保证并发仅一次成功。 */
    @Update("UPDATE t_community_comment SET status = 'PUBLISHED', reject_reason = NULL, " +
            "reviewed_by = #{reviewerId}, reviewed_at = #{now}, update_time = #{now} " +
            "WHERE id = #{id} AND deleted = 0 AND status = 'PENDING'")
    int approvePendingById(@Param("id") Long id, @Param("reviewerId") Long reviewerId,
                           @Param("now") LocalDateTime now);

    /** 人工驳回待审评论：仅未删除且 PENDING 可驳回；同时逻辑删除，评论不公开、不计数。 */
    @Update("UPDATE t_community_comment SET deleted = 1, status = 'REJECTED', reject_reason = #{note}, " +
            "reviewed_by = #{reviewerId}, reviewed_at = #{now}, update_time = #{now} " +
            "WHERE id = #{id} AND deleted = 0 AND status = 'PENDING'")
    int rejectPendingById(@Param("id") Long id, @Param("reviewerId") Long reviewerId,
                          @Param("note") String note, @Param("now") LocalDateTime now);

    /** 申诉撤销评论移除/驳回：恢复为可见的 PUBLISHED，并清空人工驳回信息（并发只生效一次）。 */
    @Update("UPDATE t_community_comment SET deleted = 0, status = 'PUBLISHED', reject_reason = NULL, " +
            "reviewed_by = NULL, reviewed_at = NULL, update_time = #{now} " +
            "WHERE id = #{id} AND (deleted = 1 OR status = 'REJECTED')")
    int restoreRemovedById(@Param("id") Long id, @Param("now") LocalDateTime now);
}
