package com.aitravel.modules.account.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 账号注销申请（V14）：7 天冷静期、可撤回、到期清理。 */
@Data
@TableName("t_account_deletion_request")
public class AccountDeletionRequest {

    public static final String PENDING = "PENDING";
    public static final String CANCELED = "CANCELED";
    public static final String COMPLETED = "COMPLETED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long userId;
    private String status;
    private String activeKey;
    private LocalDateTime requestedAt;
    private LocalDateTime executeAt;
    private LocalDateTime canceledAt;
    private LocalDateTime completedAt;
    private Integer retryCount;
    private String lastError;
    private String verificationDigest;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
