package com.aitravel.modules.community.dto;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/** 社区文章列表视图。 */
@Data
public class ArticleSummaryVO {

    private Long id;
    private Long authorId;
    private String authorName;
    private String title;
    private String summary;
    private String category;
    private String destination;
    private Integer days;
    private List<String> tags;
    private boolean aiGenerated;
    private String status;
    private String rejectReason;
    private int likeCount;
    private int favoriteCount;
    private int commentCount;
    private int viewCount;
    private boolean liked;
    private boolean favorited;
    private LocalDateTime publishedAt;
    private LocalDateTime submittedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
