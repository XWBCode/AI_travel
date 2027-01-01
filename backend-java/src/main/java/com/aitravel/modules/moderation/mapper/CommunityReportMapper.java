package com.aitravel.modules.moderation.mapper;

import com.aitravel.modules.moderation.entity.CommunityReport;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

public interface CommunityReportMapper extends BaseMapper<CommunityReport> {

    @Select("SELECT * FROM t_community_report WHERE id = #{id} FOR UPDATE")
    CommunityReport lockById(@Param("id") Long id);

    /** 对同一对象的所有待处理举报按主键顺序加锁：并发处置同一对象时统一锁序，避免死锁。 */
    @Select("SELECT * FROM t_community_report WHERE target_type = #{targetType} AND target_id = #{targetId} " +
            "AND status = 'PENDING' ORDER BY id FOR UPDATE")
    List<CommunityReport> lockPendingByTarget(@Param("targetType") String targetType,
                                              @Param("targetId") Long targetId);
}
