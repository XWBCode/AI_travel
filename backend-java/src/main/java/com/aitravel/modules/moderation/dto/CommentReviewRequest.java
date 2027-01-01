package com.aitravel.modules.moderation.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class CommentReviewRequest {

    @NotBlank(message = "decision 不能为空")
    private String decision;

    /** APPROVE 可空；REJECT 必填（服务层校验 1..300）。 */
    @Size(max = 300, message = "复核说明最多 300 个字符")
    private String note;
}
