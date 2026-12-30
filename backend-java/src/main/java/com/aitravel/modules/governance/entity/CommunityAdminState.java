package com.aitravel.modules.governance.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 部署期双人初始化仪式状态（单行 id=1）；不保存任何凭据。 */
@Data
@TableName("t_community_admin_state")
public class CommunityAdminState {

    public static final String INITIAL = "INITIAL";
    public static final String PRIMARY_DONE = "PRIMARY_DONE";
    public static final String CLOSED = "CLOSED";

    @TableId(type = IdType.INPUT)
    private Integer id;
    private String phase;
    private Long primaryAdminId;
    private Long secondaryAdminId;
    private LocalDateTime closedAt;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
