package com.aitravel.modules.account.mapper;

import com.aitravel.modules.account.entity.PrivacyAuditLog;
import org.apache.ibatis.annotations.Insert;

/** 只追加隐私审计：仅 INSERT，不提供 UPDATE/DELETE。 */
public interface PrivacyAuditLogMapper {

    @Insert("INSERT INTO t_privacy_audit_log (id, user_id, actor_id, action, result, detail, trace_id, create_time) " +
            "VALUES (#{id}, #{userId}, #{actorId}, #{action}, #{result}, #{detail}, #{traceId}, #{createTime})")
    int insertLog(PrivacyAuditLog log);
}
