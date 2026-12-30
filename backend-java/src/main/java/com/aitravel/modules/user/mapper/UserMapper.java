package com.aitravel.modules.user.mapper;

import com.aitravel.modules.user.entity.User;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface UserMapper extends BaseMapper<User> {

    @Select("SELECT * FROM t_user WHERE username = #{username} AND deleted = 0 FOR UPDATE")
    User selectByUsernameForUpdate(@Param("username") String username);

    @Select("SELECT * FROM t_user WHERE id = #{id} AND deleted = 0 FOR UPDATE")
    User selectByIdForUpdate(@Param("id") Long id);

    /** 任意状态的未删除 ADMIN（初始化前置：系统尚无任何 ADMIN 才允许 primary）。 */
    @Select("SELECT COUNT(*) FROM t_user WHERE deleted = 0 AND role = 'ADMIN'")
    long countAllAdmins();

    /** 有效 ADMIN：未删除、role=ADMIN 且 status=0。用于撤权人数约束。 */
    @Select("SELECT COUNT(*) FROM t_user WHERE deleted = 0 AND role = 'ADMIN' AND status = 0")
    long countActiveAdmins();
}
