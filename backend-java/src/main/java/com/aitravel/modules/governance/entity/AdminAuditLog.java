package com.aitravel.modules.governance.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 只追加治理审计；seq 在链头行锁下由 last_seq+1 显式分配，并纳入 hash。 */
@Data
@TableName("t_admin_audit_log")
public class AdminAuditLog {

    @TableId(value = "seq", type = IdType.INPUT)
    private Long seq;
    private String eventId;
    /** UTC 墙钟 */
    private LocalDateTime eventTimeUtc;
    private Long actorId;
    private Long reviewerId;
    private Long targetUserId;
    private String action;
    private String role;
    private String result;
    private String detail;
    private String traceId;
    private String prevHash;
    private String hash;
}
