package com.aitravel.modules.moderation.service;

import com.aitravel.modules.moderation.entity.ModerationRule;
import com.aitravel.modules.moderation.mapper.ModerationRuleMapper;
import com.aitravel.modules.moderation.mapper.ModerationScanMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** S2-4 规则引擎纯匹配单测：HOLD/FLAG 区分、版本、脱敏、非法正则跳过、故障失败关闭。 */
class ContentScreeningServiceTest {

    private final ContentScreeningService service = new ContentScreeningService(
            mock(ModerationRuleMapper.class), mock(ModerationScanMapper.class), new ObjectMapper());

    @Test
    @DisplayName("手机号 HOLD：HIGH 风险、证据脱敏为前3+****+后2")
    void phoneRuleHoldsAndMasksEvidence() {
        ContentScreeningService.ScanResult result = service.evaluateWithRules("有事打 13800138000 联系", "v1",
                List.of(rule("CONTACT_PHONE", "HIGH", "HOLD", "REGEX",
                        "(?<![0-9])1[3-9][0-9]{9}(?![0-9])", 0)));
        assertTrue(result.hold());
        assertEquals("HIGH", result.riskLevel());
        assertEquals(1, result.hits().size());
        assertEquals("138****00", result.hits().get(0).evidence());
        assertEquals("v1", result.hits().get(0).ruleVersion());
    }

    @Test
    @DisplayName("FLAG 规则只提示、不 hold（评论仍可直接发布）")
    void flagRuleDoesNotHold() {
        ContentScreeningService.ScanResult result = service.evaluateWithRules("保证最低价 100% 满意", "v1",
                List.of(rule("EXAGGERATED_CLAIM", "MEDIUM", "FLAG", "REGEX", "100%|保证最低价", 0)));
        assertFalse(result.hold());
        assertEquals("MEDIUM", result.riskLevel());
        assertEquals("EXAGGERATED_CLAIM", result.hits().get(0).code());
    }

    @Test
    @DisplayName("KEYWORD HOLD：刷单/返现命中并转待审")
    void keywordHoldRule() {
        ContentScreeningService.ScanResult result = service.evaluateWithRules("接刷单业务，详情私聊", "v1",
                List.of(rule("FRAUD_SERVICE", "HIGH", "HOLD", "KEYWORD", "刷单", 0)));
        assertTrue(result.hold());
        assertEquals("HIGH", result.riskLevel());
        assertEquals("刷单", result.hits().get(0).evidence());
    }

    @Test
    @DisplayName("忽略大小写与正则/关键词字面量处理")
    void caseInsensitiveAndKeywordLiteral() {
        ContentScreeningService.ScanResult result = service.evaluateWithRules("加我 VX: travel_88", "v1",
                List.of(rule("ADD_WECHAT", "HIGH", "HOLD", "REGEX",
                        "(vx|v信)[ :：]*[A-Za-z0-9_-]{5,}", 1)));
        assertTrue(result.hold());
        assertTrue(result.hits().get(0).evidence().toUpperCase().contains("TRAVEL_88"));
    }

    @Test
    @DisplayName("多规则命中：风险取最高、hold 为任一 HOLD；无命中 risk=null")
    void multipleHitsAggregateRisk() {
        ContentScreeningService.ScanResult result = service.evaluateWithRules("震惊！加微信 abcde12345", "v1",
                List.of(rule("TITLE_CLICKBAIT", "LOW", "FLAG", "KEYWORD", "震惊", 0),
                        rule("ADD_WECHAT", "HIGH", "HOLD", "KEYWORD", "加微信", 0)));
        assertTrue(result.hold());
        assertEquals("HIGH", result.riskLevel());
        assertEquals(2, result.hits().size());
        ContentScreeningService.ScanResult clean = service.evaluateWithRules("很实用的路线，谢谢分享。", "v1",
                List.of(rule("FRAUD_SERVICE", "HIGH", "HOLD", "KEYWORD", "刷单", 0)));
        assertFalse(clean.hold());
        assertNull(clean.riskLevel());
        assertTrue(clean.hits().isEmpty());
    }

    @Test
    @DisplayName("非法正则跳过，不影响其他规则")
    void invalidRegexSkipped() {
        ContentScreeningService.ScanResult result = service.evaluateWithRules("加微信测试", "v1",
                List.of(rule("BROKEN", "HIGH", "HOLD", "REGEX", "([a-z", 0),
                        rule("ADD_WECHAT", "HIGH", "HOLD", "KEYWORD", "加微信", 0)));
        assertEquals(1, result.hits().size());
        assertEquals("ADD_WECHAT", result.hits().get(0).code());
    }

    @Test
    @DisplayName("证据超过 60 字符截断")
    void evidenceTruncated() {
        String longUrl = "https://example.com/" + "a".repeat(100);
        ContentScreeningService.ScanResult result = service.evaluateWithRules(longUrl, "v1",
                List.of(rule("EXTERNAL_URL", "HIGH", "HOLD", "REGEX", "https?://[^ ]+", 1)));
        assertEquals(60, result.hits().get(0).evidence().length());
    }

    @Test
    @DisplayName("故障兜底：不可用结果 HOLD + MEDIUM + 说明，评论转人工")
    void unavailableResultHolds() {
        ContentScreeningService.ScanResult result = service.unavailable();
        assertTrue(result.hold());
        assertTrue(result.unavailable());
        assertEquals("UNAVAILABLE", result.rulesetVersion());
        assertEquals("MEDIUM", result.riskLevel());
        assertEquals("SCAN_UNAVAILABLE", result.hits().get(0).code());
    }

    @Test
    @DisplayName("没有 ACTIVE 规则集时 evaluate 失败关闭")
    void evaluateWithoutActiveRulesetFailsClosed() {
        ModerationRuleMapper mapper = mock(ModerationRuleMapper.class);
        when(mapper.selectActiveVersion()).thenReturn(null);
        ContentScreeningService s = new ContentScreeningService(mapper, mock(ModerationScanMapper.class), new ObjectMapper());
        ContentScreeningService.ScanResult result = s.evaluate("正常内容");
        assertTrue(result.unavailable());
        assertTrue(result.hold());
    }

    private ModerationRule rule(String code, String severity, String action, String type, String pattern, int ci) {
        ModerationRule r = new ModerationRule();
        r.setCode(code);
        r.setName("规则-" + code);
        r.setCategory("TEST");
        r.setSeverity(severity);
        r.setActionHint(action);
        r.setPatternType(type);
        r.setPattern(pattern);
        r.setCaseInsensitive(ci);
        r.setEnabled(1);
        return r;
    }
}
