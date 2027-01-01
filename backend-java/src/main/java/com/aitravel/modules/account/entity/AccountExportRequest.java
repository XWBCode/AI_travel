package com.aitravel.modules.account.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 数据导出请求（V14）：一次性 24h 下载链接，库中只存 token 哈希。 */
@Data
@TableName("t_account_export_request")
public class AccountExportRequest {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long userId;
    private String tokenHash;
    private String filePath;
    private Long fileSize;
    private LocalDateTime expiresAt;
    private LocalDateTime usedAt;
    private LocalDateTime createTime;
}
