package com.aitravel.modules.community.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 新建/编辑社区文章请求。
 * 摘要可空（服务端从正文提取）；分类与标签在 Service 做白名单/规范化。
 */
@Data
public class ArticleRequest {

    @NotBlank(message = "标题不能为空")
    @Size(max = 100, message = "标题最多 100 个字符")
    private String title;

    @Size(max = 300, message = "摘要最多 300 个字符")
    private String summary;

    @NotBlank(message = "正文不能为空")
    @Size(max = 20000, message = "正文最多 20000 个字符")
    private String content;

    @NotBlank(message = "请选择分类")
    @Size(max = 32, message = "分类最多 32 个字符")
    private String category;

    @Size(max = 64, message = "目的地最多 64 个字符")
    private String destination;

    @Min(value = 1, message = "天数至少为 1")
    @Max(value = 60, message = "天数最多 60 天")
    private Integer days;

    @Size(max = 255, message = "标签总长度最多 255 个字符")
    private String tags;
}
