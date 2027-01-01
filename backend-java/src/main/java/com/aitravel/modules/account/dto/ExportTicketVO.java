package com.aitravel.modules.account.dto;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class ExportTicketVO {
    private String fileName;
    private long size;
    private LocalDateTime expiresAt;
    /** 只在本次创建响应中返回的一次性下载链接（24h 内有效、仅可下载一次） */
    private String downloadUrl;
}
