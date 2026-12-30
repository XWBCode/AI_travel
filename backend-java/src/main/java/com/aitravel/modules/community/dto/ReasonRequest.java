package com.aitravel.modules.community.dto;

import jakarta.validation.constraints.Size;
import lombok.Data;

/** 驳回/下架原因。驳回必填由 Service 校验；下架可空。 */
@Data
public class ReasonRequest {

    @Size(max = 300, message = "原因最多 300 个字符")
    private String reason;
}
