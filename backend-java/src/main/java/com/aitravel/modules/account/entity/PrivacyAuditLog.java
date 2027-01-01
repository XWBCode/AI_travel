package com.aitravel.modules.account.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 只追加隐私审计（V14）：应用只 INSERT/SELECT + 数据库触发器拒绝 UPDATE/DELETE。 */
@Data
@TableName("t_privacy_audit_log")
public class PrivacyAuditLog {

    public static final String DELETE_REQUEST = "DELETE_REQUEST";
    public static final String DELETE_CANCEL = "DELETE_CANCEL";
    public static final String DELETE_COMPLETE = "DELETE_COMPLETE";
    public static final String DELETE_REPLAY = "DELETE_REPLAY";
    public static final String EXPORT_REQUEST = "EXPORT_REQUEST";
    public static final String EXPORT_DOWNLOAD = "EXPORT_DOWNLOAD";

    @TableId(value = "id", type = IdType.INPUT)
    private Long id;
    private Long userId;
    private Long actorId;
    private String action;
    private String result;
    private String detail;
    private String traceId;
    private LocalDateTime createTime;
}
