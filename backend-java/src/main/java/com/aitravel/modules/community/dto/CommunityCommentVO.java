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
    private LocalDateTime createTime;
}
