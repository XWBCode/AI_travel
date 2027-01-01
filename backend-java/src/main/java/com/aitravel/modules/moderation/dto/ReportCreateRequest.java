package com.aitravel.modules.moderation.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class ReportCreateRequest {

    @NotBlank(message = "targetType 不能为空")
    private String targetType;

    @NotNull(message = "targetId 不能为空")
    private Long targetId;

    @NotBlank(message = "举报类型不能为空")
    private String reasonCode;

    @Size(max = 500, message = "补充说明最多 500 个字符")
    private String detail;
}
