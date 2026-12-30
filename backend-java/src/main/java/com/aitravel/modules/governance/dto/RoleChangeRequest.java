package com.aitravel.modules.governance.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class RoleChangeRequest {

    @NotBlank(message = "action 不能为空")
    private String action;

    @NotBlank(message = "目标用户名不能为空")
    @Size(max = 64, message = "用户名过长")
    private String username;

    @Size(max = 32, message = "角色名过长")
    private String role;

    @Size(max = 300, message = "原因最多 300 个字符")
    private String reason;
}
