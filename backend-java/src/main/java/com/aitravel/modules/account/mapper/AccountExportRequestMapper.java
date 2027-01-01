package com.aitravel.modules.account.mapper;

import com.aitravel.modules.account.entity.AccountExportRequest;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

public interface AccountExportRequestMapper extends BaseMapper<AccountExportRequest> {

    @Select("SELECT * FROM t_account_export_request WHERE token_hash = #{tokenHash} FOR UPDATE")
    AccountExportRequest lockByTokenHash(@Param("tokenHash") String tokenHash);

    @Select("SELECT * FROM t_account_export_request WHERE user_id = #{userId}")
    List<AccountExportRequest> selectByUserId(@Param("userId") Long userId);
}
