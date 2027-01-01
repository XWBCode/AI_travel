package com.aitravel.modules.moderation.mapper;

import com.aitravel.modules.moderation.entity.ModerationScan;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

public interface ModerationScanMapper extends BaseMapper<ModerationScan> {

    @Select("SELECT * FROM t_moderation_scan WHERE target_type = #{targetType} AND target_id = #{targetId} " +
            "ORDER BY id DESC LIMIT 1")
    ModerationScan selectLatest(@Param("targetType") String targetType, @Param("targetId") Long targetId);

    /** 批量取每个目标的最新一条扫描（审核列表/待审评论队列用）。 */
    @Select("<script>SELECT s.* FROM t_moderation_scan s JOIN (" +
            "SELECT target_id, MAX(id) AS max_id FROM t_moderation_scan " +
            "WHERE target_type = #{targetType} AND target_id IN " +
            "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach> " +
            "GROUP BY target_id) latest ON s.id = latest.max_id</script>")
    List<ModerationScan> selectLatestByTargets(@Param("targetType") String targetType,
                                               @Param("ids") Collection<Long> ids);
}
