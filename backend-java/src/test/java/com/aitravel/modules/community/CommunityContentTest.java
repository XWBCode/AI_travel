package com.aitravel.modules.community;

import com.aitravel.modules.community.service.CommunityContent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 社区内容纯规则测试（不依赖数据库）。
 * 状态机/权限/计数事务由端到端 verify_community.py 连真实 MySQL 复核。
 */
class CommunityContentTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    @DisplayName("分类白名单：合法通过、非法拒绝")
    void categoryWhitelist() {
        assertEquals("美食", CommunityContent.normalizeCategory(" 美食 "));
        assertThrows(IllegalArgumentException.class, () -> CommunityContent.normalizeCategory("购物"));
        assertThrows(IllegalArgumentException.class, () -> CommunityContent.normalizeCategory(null));
    }

    @Test
    @DisplayName("标签：去 #、去空项、去重，最多 5 个且每个不超过 16 字")
    void tagsNormalization() {
        List<String> tags = CommunityContent.normalizeTags(" #美食, 成都 ,,美食 ");
        assertEquals(List.of("美食", "成都"), tags);
        assertEquals("美食,成都", CommunityContent.joinTags(tags));
        assertThrows(IllegalArgumentException.class,
                () -> CommunityContent.normalizeTags("a,b,c,d,e,f"));
        assertThrows(IllegalArgumentException.class,
                () -> CommunityContent.normalizeTags("一二三四五六七八九十一二三四五六七"));
    }

    @Test
    @DisplayName("摘要：为空时从 Markdown 正文提取，非空时保留并限制长度")
    void summaryFallback() {
        String derived = CommunityContent.normalizeSummary("", "# 成都\n\n**三天** 美食之旅，慢慢走。");
        assertTrue(derived.contains("成都"));
        assertTrue(derived.contains("三天"));
        assertTrue(derived.length() <= 140);
        assertEquals("我的摘要", CommunityContent.normalizeSummary(" 我的摘要 ", "正文"));
        String longText = "字".repeat(400);
        assertEquals(300, CommunityContent.normalizeSummary(longText, "正文").length());
    }

    @Test
    @DisplayName("行程转 Markdown：包含标题/每日/预算显示/提醒与 AI 标识，不泄露预算数值")
    void planToMarkdown() throws Exception {
        ObjectNode plan = MAPPER.createObjectNode();
        plan.put("title", "成都三天美食之旅");
        ObjectNode basic = plan.putObject("basic");
        basic.put("destination", "成都");
        basic.put("days", 3);
        basic.put("travelers", 2);
        basic.put("startDate", "2026-12-30");
        basic.put("endDate", "2027-01-01");
        var days = plan.putArray("days");
        ObjectNode day = days.addObject();
        day.put("dayIndex", 1);
        day.put("date", "2026-12-30");
        day.put("city", "成都");
        day.put("theme", "老城初体验");
        var items = day.putArray("items");
        ObjectNode item = items.addObject();
        item.put("title", "宽窄巷子漫步");
        item.put("startTime", "09:00");
        item.put("endTime", "11:00");
        item.put("note", "慢慢走");
        ObjectNode budget = plan.putObject("budget");
        var budgetItems = budget.putArray("items");
        ObjectNode budgetItem = budgetItems.addObject();
        budgetItem.put("label", "交通");
        ObjectNode amount = budgetItem.putObject("amount");
        amount.put("value", 12345);
        amount.put("display", "待核实");
        var risks = plan.putArray("risks");
        risks.add("部分场馆可能需要预约");

        String md = CommunityContent.planToMarkdown(plan);
        assertTrue(md.startsWith("# 成都三天美食之旅"));
        assertTrue(md.contains("## Day 1 · 2026-12-30 · 成都"));
        assertTrue(md.contains("- 09:00–11:00 宽窄巷子漫步 — 慢慢走"));
        assertTrue(md.contains("- 交通：待核实"));
        assertTrue(md.contains("- 部分场馆可能需要预约"));
        assertTrue(md.contains("由 AI 根据已完成行程自动整理"));
        assertFalse(md.contains("12345"), "预算不得抄 value，只能抄 display");
    }

    @Test
    @DisplayName("存储标签可拆分回列表")
    void splitTags() {
        assertEquals(List.of(), CommunityContent.splitTags(""));
        assertEquals(List.of("美食", "成都"), CommunityContent.splitTags("美食,成都"));
    }
}
