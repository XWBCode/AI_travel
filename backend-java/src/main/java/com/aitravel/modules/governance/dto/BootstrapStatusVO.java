package com.aitravel.modules.governance.dto;

import lombok.Data;

/** 初始化入口可用性；不返回配置用户名、凭据或 deadline 明细。 */
@Data
public class BootstrapStatusVO {

    private String phase;
    private boolean primaryAvailable;
    private boolean secondaryAvailable;
    private String reason;
}
