package com.aitravel.modules.community.service;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 社区内容的纯函数规则：分类、标签、摘要、由行程整理 Markdown。
 * 抽成无状态工具类，便于单测，也让 Controller/Service 不各自写一套校验。
 */
public final class CommunityContent {

    public static final List<String> CATEGORIES = List.of(
            "游记攻略", "美食", "住宿", "交通", "行程灵感", "其他");

    public static final int MAX_TAGS = 5;
    public static final int MAX_TAG_LENGTH = 16;
    public static final int MAX_SUMMARY_LENGTH = 300;

    private CommunityContent() {
    }

    public static String normalizeCategory(String raw) {
        String category = raw == null ? "" : raw.trim();
        if (!CATEGORIES.contains(category)) {
            throw new IllegalArgumentException("分类不在允许范围：" + CATEGORIES);
        }
        return category;
    }

    /**
     * 把逗号/中文逗号分隔的标签规范化：去空白、去 # 前缀、去重、限制 5 个 × 16 字符。
     * 返回规范化后的列表；这里的异常由 Service 转成 BAD_REQUEST。
     */
    public static List<String> normalizeTags(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String part : raw.split("[,，]")) {
            String tag = part.trim();
            while (tag.startsWith("#")) {
                tag = tag.substring(1).trim();
            }
            if (tag.isEmpty()) {
                continue;
            }
            if (tag.length() > MAX_TAG_LENGTH) {
                throw new IllegalArgumentException("单个标签最多 " + MAX_TAG_LENGTH + " 个字符");
            }
            unique.add(tag);
        }
        if (unique.size() > MAX_TAGS) {
            throw new IllegalArgumentException("标签最多 " + MAX_TAGS + " 个");
        }
        return new ArrayList<>(unique);
    }

    public static String joinTags(List<String> tags) {
        return tags == null ? "" : String.join(",", tags);
    }

    public static List<String> splitTags(String stored) {
        if (stored == null || stored.isBlank()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (String part : stored.split(",")) {
            if (!part.isBlank()) {
                result.add(part.trim());
            }
        }
        return result;
    }

    /** 摘要为空时从正文推导，避免列表出现空摘要；结果不超过 300 字符。 */
    public static String normalizeSummary(String rawSummary, String content) {
        String summary = rawSummary == null ? "" : rawSummary.trim();
        if (!summary.isEmpty()) {
            return summary.length() > MAX_SUMMARY_LENGTH
                    ? summary.substring(0, MAX_SUMMARY_LENGTH - 1) + "…" : summary;
        }
        String plain = content == null ? "" : content
                .replaceAll("(?s)```.*?```", " ")
                .replaceAll("(?m)^#{1,6}\\s*", " ")
                .replaceAll("[*_>`~\\[\\]()#-]", " ")
                .replaceAll("\\s+", " ")
                .trim();
        if (plain.isEmpty()) {
            return "旅行记录";
        }
        return plain.length() <= 140 ? plain : plain.substring(0, 140) + "…";
    }

    /**
     * 由已完成的计划整理可编辑的 Markdown 草稿。
     * 只使用计划里已有的标题/主题/备注（不编造数值）；预算只抄 FactField.display。
     */
    public static String planToMarkdown(JsonNode plan) {
        if (plan == null || plan.isMissingNode() || plan.isNull()) {
            throw new IllegalArgumentException("行程内容为空，无法生成游记");
        }
        String title = oneLine(text(plan, "title", "我的旅行"));
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(title).append("\n\n");

        JsonNode basic = plan.path("basic");
        StringBuilder meta = new StringBuilder();
        String destination = oneLine(text(basic, "destination", ""));
        if (!destination.isEmpty()) {
            meta.append(destination);
        }
        int days = basic.path("days").asInt(0);
        if (days > 0) {
            appendMeta(meta, days + " 天");
        }
        int travelers = basic.path("travelers").asInt(0);
        if (travelers > 0) {
            appendMeta(meta, travelers + " 人");
        }
        String startDate = oneLine(text(basic, "startDate", ""));
        String endDate = oneLine(text(basic, "endDate", ""));
        if (!startDate.isEmpty()) {
            appendMeta(meta, endDate.isEmpty() ? startDate + " 出发" : startDate + " 至 " + endDate);
        }
        if (meta.length() > 0) {
            sb.append("> ").append(meta).append("\n\n");
        }
        sb.append("这是一篇根据已完成行程整理的旅行记录，行程安排如下。\n\n");

        JsonNode dayNodes = plan.path("days");
        if (dayNodes.isArray()) {
            for (JsonNode day : dayNodes) {
                int dayIndex = day.path("dayIndex").asInt(0);
                sb.append("## Day ").append(dayIndex);
                String date = oneLine(text(day, "date", ""));
                if (!date.isEmpty()) {
                    sb.append(" · ").append(date);
                }
                String city = oneLine(text(day, "city", ""));
                if (!city.isEmpty()) {
                    sb.append(" · ").append(city);
                }
                sb.append("\n\n");
                String theme = oneLine(text(day, "theme", ""));
                if (!theme.isEmpty()) {
                    sb.append("**主题**：").append(theme).append("\n\n");
                }
                JsonNode items = day.path("items");
                if (items.isArray() && !items.isEmpty()) {
                    for (JsonNode item : items) {
                        String itemTitle = oneLine(text(item, "title", ""));
                        if (itemTitle.isEmpty()) {
                            continue;
                        }
                        sb.append("- ");
                        String st = oneLine(text(item, "startTime", ""));
                        String et = oneLine(text(item, "endTime", ""));
                        if (!st.isEmpty()) {
                            sb.append(st);
                            if (!et.isEmpty()) {
                                sb.append("–").append(et);
                            }
                            sb.append(" ");
                        }
                        sb.append(itemTitle);
                        String note = oneLine(text(item, "note", ""));
                        if (!note.isEmpty()) {
                            sb.append(" — ").append(note);
                        }
                        sb.append("\n");
                    }
                    sb.append("\n");
                }
            }
        }

        JsonNode budgetItems = plan.path("budget").path("items");
        if (budgetItems.isArray() && !budgetItems.isEmpty()) {
            sb.append("## 预算\n\n");
            for (JsonNode item : budgetItems) {
                String label = oneLine(text(item, "label", "其他"));
                String display = oneLine(text(item.path("amount"), "display", "待核实"));
                sb.append("- ").append(label).append("：").append(display).append("\n");
            }
            sb.append("\n");
        }

        JsonNode risks = plan.path("risks");
        if (risks.isArray() && !risks.isEmpty()) {
            sb.append("## 出发前提醒\n\n");
            for (JsonNode risk : risks) {
                String text = oneLine(risk.asText(""));
                if (!text.isEmpty()) {
                    sb.append("- ").append(text).append("\n");
                }
            }
            sb.append("\n");
        }

        sb.append("---\n\n");
        sb.append("> 本文由 AI 根据已完成行程自动整理，仅作为旅行记录参考；")
                .append("天气、票价、开放时间等实时信息请以实际为准。\n");

        if (sb.length() > 19500) {
            return sb.substring(0, 19500) + "\n\n> 内容较长，已截断。\n";
        }
        return sb.toString();
    }

    private static void appendMeta(StringBuilder meta, String part) {
        if (meta.length() > 0) {
            meta.append(" · ");
        }
        meta.append(part);
    }

    private static String text(JsonNode node, String field, String fallback) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return fallback;
        }
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || value.isMissingNode()) {
            return fallback;
        }
        String text = value.asText();
        return text == null || text.isBlank() ? fallback : text;
    }

    private static String oneLine(String text) {
        return text == null ? "" : text.replaceAll("\\s+", " ").trim();
    }

    /** 在日志/异常中安全显示小写分类/状态，避免 null。 */
    public static String lower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }
}
