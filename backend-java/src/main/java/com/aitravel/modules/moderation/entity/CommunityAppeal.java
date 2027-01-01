package com.aitravel.modules.moderation.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 内容处置申诉（V11）：同一处置只能申诉一次（action_id 唯一），限处置后 7 天。 */
@Data
@TableName("t_community_appeal")
public class CommunityAppeal {

    public static final String PENDING_REVIEW = "PENDING_REVIEW";
    public static final String UPHELD = "UPHELD";
    public static final String OVERTURNED = "OVERTURNED";

    public static final String DECISION_UPHOLD = "UPHOLD";
    public static final String DECISION_OVERTURN = "OVERTURN";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long actionId;
    private Long appellantId;
    private Long articleId;
    private String targetType;
    private Long targetId;
    private String reason;
    private String status;
    private Long reviewerId;
    private String reviewNote;
    private LocalDateTime reviewedAt;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
