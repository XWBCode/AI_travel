package com.aitravel.modules.governance.dto;

import lombok.Data;

/** 审计列表视图；不含任何凭据（凭据从不写入审计）。eventTimeUtc 为规范化 UTC 字符串。 */
@Data
public class AdminAuditLogVO {

    private Long seq;
    private String eventId;
    private String eventTimeUtc;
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
