package com.aitravel.modules.moderation.mapper;

import com.aitravel.modules.moderation.entity.ModerationAuditLog;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 只追加审核记录：只提供 INSERT/SELECT，不提供 UPDATE/DELETE（与 DB 触发器共同防误改）。 */
public interface ModerationAuditLogMapper {

    @Insert("INSERT INTO t_moderation_audit_log (id, actor_id, action, target_type, target_id, article_id, " +
            "target_user_id, reason, before_status, after_status, detail, trace_id, create_time) VALUES " +
            "(#{id}, #{actorId}, #{action}, #{targetType}, #{targetId}, #{articleId}, #{targetUserId}, " +
            "#{reason}, #{beforeStatus}, #{afterStatus}, #{detail}, #{traceId}, #{createTime})")
    int insertLog(ModerationAuditLog log);

    @Select("<script>SELECT * FROM t_moderation_audit_log " +
            "<where>" +
            "<if test='action != null'> AND action = #{action}</if>" +
            "<if test='targetType != null'> AND target_type = #{targetType}</if>" +
            "</where> ORDER BY create_time DESC, id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<ModerationAuditLog> selectPage(@Param("action") String action,
                                       @Param("targetType") String targetType,
                                       @Param("offset") long offset,
                                       @Param("limit") long limit);

    @Select("<script>SELECT COUNT(*) FROM t_moderation_audit_log " +
            "<where>" +
            "<if test='action != null'> AND action = #{action}</if>" +
            "<if test='targetType != null'> AND target_type = #{targetType}</if>" +
            "</where></script>")
    long count(@Param("action") String action, @Param("targetType") String targetType);
}
