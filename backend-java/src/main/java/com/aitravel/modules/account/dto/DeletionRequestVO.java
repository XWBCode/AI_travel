package com.aitravel.modules.account.dto;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class DeletionRequestVO {
    private Long requestId;
    private String status;
    private LocalDateTime requestedAt;
    private LocalDateTime executeAt;
    private String message;
}
