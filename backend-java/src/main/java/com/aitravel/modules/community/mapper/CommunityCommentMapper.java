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

    /** 申诉撤销评论移除：仅 deleted=1 可恢复为可见。 */
    @Update("UPDATE t_community_comment SET deleted = 0, update_time = #{now} " +
            "WHERE id = #{id} AND deleted = 1")
    int restoreRemovedById(@Param("id") Long id, @Param("now") LocalDateTime now);
}
