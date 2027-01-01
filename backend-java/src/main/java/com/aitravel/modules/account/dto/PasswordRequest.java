package com.aitravel.modules.account.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class PasswordRequest {
    @NotBlank(message = "密码不能为空")
    @Size(max = 100, message = "密码过长")
    private String password;
}
