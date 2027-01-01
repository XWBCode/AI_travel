package com.aitravel.modules.moderation.mapper;

import com.aitravel.modules.moderation.entity.CommunityReport;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

public interface CommunityReportMapper extends BaseMapper<CommunityReport> {

    @Select("SELECT * FROM t_community_report WHERE id = #{id} FOR UPDATE")
    CommunityReport lockById(@Param("id") Long id);

    /** 同一对象的待处理举报（不加锁）：处置成功后由胜出事务用条件更新自动关闭，避免多行锁互相等待。 */
    @Select("SELECT * FROM t_community_report WHERE target_type = #{targetType} AND target_id = #{targetId} " +
            "AND status = 'PENDING' ORDER BY id ASC")
    List<CommunityReport> selectPendingByTarget(@Param("targetType") String targetType,
                                                @Param("targetId") Long targetId);
}
