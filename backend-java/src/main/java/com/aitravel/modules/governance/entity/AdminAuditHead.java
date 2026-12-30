package com.aitravel.modules.governance.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("t_admin_audit_head")
public class AdminAuditHead {

    @TableId(type = IdType.INPUT)
    private Integer id;
    private Long lastSeq;
    private String lastHash;
    private Long recordCount;
    private LocalDateTime updatedAt;
}
