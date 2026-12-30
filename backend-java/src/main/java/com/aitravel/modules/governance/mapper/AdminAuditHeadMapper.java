package com.aitravel.modules.governance.mapper;

import com.aitravel.modules.governance.entity.AdminAuditHead;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface AdminAuditHeadMapper {

    @Select("SELECT * FROM t_admin_audit_head WHERE id = 1")
    AdminAuditHead selectHead();

    @Select("SELECT * FROM t_admin_audit_head WHERE id = 1 FOR UPDATE")
    AdminAuditHead lockHead();

    @Update("UPDATE t_admin_audit_head SET last_seq = #{lastSeq}, last_hash = #{lastHash}, " +
            "record_count = #{recordCount}, updated_at = NOW() WHERE id = 1")
    int updateHead(@Param("lastSeq") long lastSeq, @Param("lastHash") String lastHash,
                   @Param("recordCount") long recordCount);
}
