package com.aitravel.modules.governance.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** Bootstrap 失败限流桶；只保存计数与时间，不保存凭据。 */
@Data
@TableName("t_bootstrap_attempt")
public class BootstrapAttempt {

    @TableId(type = IdType.INPUT)
    private String bucket;
    private LocalDateTime windowStart;
    private Integer failCount;
    private LocalDateTime lockedUntil;
    private LocalDateTime updatedAt;
}
