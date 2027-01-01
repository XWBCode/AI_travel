package com.aitravel.modules.moderation.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class AppealCreateRequest {

    @NotNull(message = "actionId 不能为空")
    private Long actionId;

    @NotBlank(message = "申诉说明不能为空")
    @Size(max = 500, message = "申诉说明最多 500 个字符")
    private String reason;
}
