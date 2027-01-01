package com.aitravel.modules.moderation.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class ResolveReportRequest {

    @NotBlank(message = "decision 不能为空")
    private String decision;

    @NotBlank(message = "处理说明不能为空")
    @Size(max = 300, message = "处理说明最多 300 个字符")
    private String note;
}
