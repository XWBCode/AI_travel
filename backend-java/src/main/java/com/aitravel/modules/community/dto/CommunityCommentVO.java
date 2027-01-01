package com.aitravel.modules.community.dto;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class CommunityCommentVO {

    private Long id;
    private Long articleId;
    private Long authorId;
    private String authorName;
    private String content;
    /** PUBLISHED / PENDING（命中辅助规则待人工复核）/ REJECTED */
    private String status;
    private String rejectReason;
    private LocalDateTime createTime;
}
