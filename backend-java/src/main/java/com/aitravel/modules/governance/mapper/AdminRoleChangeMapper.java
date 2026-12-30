package com.aitravel.modules.governance.mapper;

import com.aitravel.modules.governance.entity.AdminRoleChange;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

public interface AdminRoleChangeMapper extends BaseMapper<AdminRoleChange> {

    @Select("SELECT * FROM t_admin_role_change WHERE id = #{id} FOR UPDATE")
    AdminRoleChange lockById(@Param("id") Long id);

    @Select("SELECT * FROM t_admin_role_change WHERE token_hash = #{tokenHash} FOR UPDATE")
    AdminRoleChange lockByTokenHash(@Param("tokenHash") String tokenHash);

    @Select("SELECT * FROM t_admin_role_change WHERE status IN ('PENDING_REVIEW','APPROVED') " +
            "AND expires_at < NOW() ORDER BY id LIMIT 100 FOR UPDATE")
    List<AdminRoleChange> lockExpired();
}
