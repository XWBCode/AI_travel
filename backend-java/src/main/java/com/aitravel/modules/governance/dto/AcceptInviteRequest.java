package com.aitravel.modules.governance.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class AcceptInviteRequest {

    @NotBlank(message = "邀请码不能为空")
    @Size(max = 256, message = "邀请码格式不合法")
    private String code;

    @NotBlank(message = "当前密码不能为空")
    @Size(max = 128, message = "密码过长")
    private String password;
}
