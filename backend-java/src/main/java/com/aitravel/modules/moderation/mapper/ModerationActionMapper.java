package com.aitravel.modules.moderation.mapper;

import com.aitravel.modules.moderation.entity.ModerationAction;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

public interface ModerationActionMapper extends BaseMapper<ModerationAction> {

    /** 候选可申诉处置：本人、可申诉、未过期、尚无申诉；当前内容状态由 Service 再核对。 */
    @Select("SELECT * FROM t_moderation_action a WHERE a.target_user_id = #{userId} " +
            "AND a.appealable = 1 AND a.appeal_deadline > #{now} " +
            "AND NOT EXISTS (SELECT 1 FROM t_community_appeal ap WHERE ap.action_id = a.id) " +
            "ORDER BY a.create_time DESC, a.id DESC LIMIT 100")
    List<ModerationAction> selectAppealCandidates(@Param("userId") Long userId,
                                                  @Param("now") LocalDateTime now);
}
