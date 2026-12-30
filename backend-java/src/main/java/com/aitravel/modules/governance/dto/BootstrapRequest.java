package com.aitravel.modules.governance.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 初始化二次验证当前密码；凭据通过 X-Bootstrap-Token 请求头传入，不写入日志。 */
@Data
public class BootstrapRequest {

    @NotBlank(message = "当前密码不能为空")
    @Size(max = 128, message = "密码过长")
    private String password;
}
