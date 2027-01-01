package com.aitravel.modules.moderation.mapper;

import com.aitravel.modules.moderation.entity.CommunityAppeal;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface CommunityAppealMapper extends BaseMapper<CommunityAppeal> {

    @Select("SELECT * FROM t_community_appeal WHERE id = #{id} FOR UPDATE")
    CommunityAppeal lockById(@Param("id") Long id);

    @Select("SELECT * FROM t_community_appeal WHERE action_id = #{actionId}")
    CommunityAppeal selectByActionId(@Param("actionId") Long actionId);
}
