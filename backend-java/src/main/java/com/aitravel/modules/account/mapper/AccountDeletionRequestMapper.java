package com.aitravel.modules.account.mapper;

import com.aitravel.modules.account.entity.AccountDeletionRequest;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

public interface AccountDeletionRequestMapper extends BaseMapper<AccountDeletionRequest> {

    @Select("SELECT * FROM t_account_deletion_request WHERE id = #{id} FOR UPDATE")
    AccountDeletionRequest lockById(@Param("id") Long id);

    @Select("SELECT * FROM t_account_deletion_request WHERE user_id = #{userId} AND status = 'PENDING' FOR UPDATE")
    AccountDeletionRequest lockPendingByUserId(@Param("userId") Long userId);

    @Select("SELECT * FROM t_account_deletion_request WHERE active_key = #{userId} AND status = 'PENDING' FOR UPDATE")
    AccountDeletionRequest lockPendingByActiveKey(@Param("userId") Long userId);

    @Select("SELECT id FROM t_account_deletion_request WHERE status = 'PENDING' AND execute_at <= #{now} " +
            "ORDER BY execute_at ASC, id ASC LIMIT #{limit}")
    List<Long> selectDueIds(@Param("now") LocalDateTime now, @Param("limit") int limit);
}
