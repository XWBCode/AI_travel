package com.aitravel.modules.governance.mapper;

import com.aitravel.modules.governance.entity.AdminAuditLog;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 审计日志 Mapper 只提供 INSERT / SELECT，不提供 UPDATE / DELETE。
 * 这是应用层防篡改的一部分；数据库触发器与生产账号权限收紧是额外纵深。
 */
public interface AdminAuditLogMapper {

    @Insert("INSERT INTO t_admin_audit_log (seq, event_id, event_time_utc, actor_id, reviewer_id, " +
            "target_user_id, action, role, result, detail, trace_id, prev_hash, hash) VALUES " +
            "(#{seq}, #{eventId}, #{eventTimeUtc}, #{actorId}, #{reviewerId}, #{targetUserId}, #{action}, " +
            "#{role}, #{result}, #{detail}, #{traceId}, #{prevHash}, #{hash})")
    int insertLog(AdminAuditLog log);

    @Select("SELECT * FROM t_admin_audit_log ORDER BY seq ASC")
    List<AdminAuditLog> selectAllAsc();

    @Select("SELECT * FROM t_admin_audit_log ORDER BY seq ASC LIMIT #{limit} OFFSET #{offset}")
    List<AdminAuditLog> selectPageAsc(@Param("offset") long offset, @Param("limit") long limit);

    @Select("SELECT COUNT(*) FROM t_admin_audit_log")
    long countAll();
}
