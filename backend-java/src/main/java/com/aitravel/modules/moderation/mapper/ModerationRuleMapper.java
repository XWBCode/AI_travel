package com.aitravel.modules.moderation.mapper;

import com.aitravel.modules.moderation.entity.ModerationRule;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

public interface ModerationRuleMapper extends BaseMapper<ModerationRule> {

    /** 当前启用的规则集版本（同一时刻仅一个 ACTIVE；按启用时间/版本取最新）。 */
    @Select("SELECT version FROM t_moderation_ruleset WHERE status = 'ACTIVE' " +
            "ORDER BY activated_at DESC, version DESC LIMIT 1")
    String selectActiveVersion();

    @Select("SELECT * FROM t_moderation_rule WHERE ruleset_version = #{version} AND enabled = 1 ORDER BY id ASC")
    List<ModerationRule> selectEnabledByVersion(@Param("version") String version);
}
