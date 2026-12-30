package com.aitravel.modules.governance.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class RoleReviewRequest {

    @NotBlank(message = "decision 不能为空")
    private String decision;

    @Size(max = 300, message = "原因最多 300 个字符")
    private String reason;
}
