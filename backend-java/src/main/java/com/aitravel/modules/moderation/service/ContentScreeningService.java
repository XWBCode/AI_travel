package com.aitravel.modules.moderation.service;

import com.aitravel.modules.moderation.dto.ModerationHitVO;
import com.aitravel.modules.moderation.entity.ModerationRule;
import com.aitravel.modules.moderation.entity.ModerationScan;
import com.aitravel.modules.moderation.mapper.ModerationRuleMapper;
import com.aitravel.modules.moderation.mapper.ModerationScanMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 敏感内容**规则化辅助筛查**（S2-4）。
 *
 * <p>只做确定性关键词/正则匹配：结果仅用于审核台辅助提示与高风险评论转人工待审，
 * 不自动通过、不自动拒绝、不自动处罚。规则集版本化存放在数据库；命中明细保存规则代码/名称/
 * 级别/动作提示/规则版本/命中片段，便于人工复核与追溯。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ContentScreeningService {

    public static final String TARGET_ARTICLE = "ARTICLE";
    public static final String TARGET_COMMENT = "COMMENT";
    public static final String UNAVAILABLE = "UNAVAILABLE";
    private static final int MAX_EVIDENCE = 60;

    private final ModerationRuleMapper ruleMapper;
    private final ModerationScanMapper scanMapper;
    private final ObjectMapper objectMapper;

    /** 评估一段文本（文章为标题+摘要+正文+标签；评论为正文）。异常时返回失败关闭结果，不抛给内容写入。 */
    @Transactional(readOnly = true)
    public ScanResult evaluate(String content) {
        String version;
        List<ModerationRule> rules;
        try {
            version = ruleMapper.selectActiveVersion();
            if (version == null || version.isBlank()) {
                log.error("辅助规则集不可用：没有 ACTIVE 规则集，转人工复核");
                return unavailable();
            }
            rules = ruleMapper.selectEnabledByVersion(version);
        } catch (RuntimeException e) {
            log.error("辅助规则读取失败（失败关闭转人工） error={}", e.getClass().getSimpleName());
            return unavailable();
        }
        return evaluateWithRules(content, version, rules == null ? List.of() : rules);
    }

    /** 纯匹配逻辑（包内可见，单测直接验证规则匹配/脱敏/风险聚合）。 */
    ScanResult evaluateWithRules(String content, String version, List<ModerationRule> rules) {
        String text = content == null ? "" : content;
        List<Hit> hits = new ArrayList<>();
        for (ModerationRule rule : rules) {
            if (rule == null || rule.getPattern() == null || rule.getPattern().isBlank()) {
                continue;
            }
            boolean caseInsensitive = rule.getCaseInsensitive() != null && rule.getCaseInsensitive() == 1;
            int flags = caseInsensitive ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0;
            try {
                String patternText = ModerationRule.PATTERN_KEYWORD.equalsIgnoreCase(rule.getPatternType())
                        ? Pattern.quote(rule.getPattern()) : rule.getPattern();
                Pattern pattern = Pattern.compile(patternText, flags);
                Matcher matcher = pattern.matcher(text);
                if (!matcher.find()) {
                    continue;
                }
                hits.add(new Hit(
                        upper(rule.getCode()),
                        rule.getName(),
                        upper(rule.getCategory()),
                        upper(rule.getSeverity()),
                        upper(rule.getActionHint()),
                        version,
                        sanitizeEvidence(rule.getCode(), matcher.group())));
            } catch (PatternSyntaxException e) {
                log.warn("辅助规则正则无效，已跳过 ruleCode={} version={}", rule.getCode(), version);
            }
        }
        String risk = null;
        boolean hold = false;
        for (Hit hit : hits) {
            risk = maxRisk(risk, hit.severity());
            if (ModerationRule.ACTION_HOLD.equalsIgnoreCase(hit.actionHint())) {
                hold = true;
            }
        }
        return new ScanResult(version, risk, hold, List.copyOf(hits), false);
    }

    /** 写入扫描记录；必须与内容写入处于同一事务（失败会回滚内容写入）。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public ModerationScan record(ScanResult result, String targetType, Long targetId,
                                 Long articleId, Long authorId) {
        if (result == null) {
            result = unavailable();
        }
        ModerationScan scan = new ModerationScan();
        scan.setTargetType(upper(targetType));
        scan.setTargetId(targetId);
        scan.setArticleId(articleId);
        scan.setAuthorId(authorId);
        scan.setRulesetVersion(result.rulesetVersion());
        scan.setRiskLevel(result.riskLevel());
        scan.setHold(result.hold() ? 1 : 0);
        scan.setHitCount(result.hits().size());
        scan.setHitsJson(serialize(result.hits()));
        scan.setCreateTime(LocalDateTime.now());
        scanMapper.insert(scan);
        return scan;
    }

    @Transactional(readOnly = true)
    public ModerationScan latest(String targetType, Long targetId) {
        if (targetType == null || targetId == null) {
            return null;
        }
        return scanMapper.selectLatest(upper(targetType), targetId);
    }

    @Transactional(readOnly = true)
    public Map<Long, ModerationScan> latestFor(String targetType, Collection<Long> targetIds) {
        if (targetType == null || targetIds == null || targetIds.isEmpty()) {
            return Map.of();
        }
        List<Long> clean = targetIds.stream().filter(Objects::nonNull).distinct().toList();
        if (clean.isEmpty()) {
            return Map.of();
        }
        Map<Long, ModerationScan> result = new HashMap<>();
        for (ModerationScan scan : scanMapper.selectLatestByTargets(upper(targetType), clean)) {
            result.put(scan.getTargetId(), scan);
        }
        return result;
    }

    public List<ModerationHitVO> toHitVOs(ModerationScan scan) {
        if (scan == null || scan.getHitsJson() == null || scan.getHitsJson().isBlank()) {
            return List.of();
        }
        try {
            List<Hit> hits = objectMapper.readValue(scan.getHitsJson(), new TypeReference<List<Hit>>() {
            });
            List<ModerationHitVO> result = new ArrayList<>(hits.size());
            for (Hit hit : hits) {
                result.add(new ModerationHitVO(hit.code(), hit.name(), hit.category(), hit.severity(),
                        hit.actionHint(), hit.ruleVersion(), hit.evidence()));
            }
            return result;
        } catch (Exception e) {
            log.warn("辅助扫描命中 JSON 解析失败 scanId={} error={}", scan.getId(), e.getClass().getSimpleName());
            return List.of();
        }
    }

    public ScanResult unavailable() {
        Hit hit = new Hit("SCAN_UNAVAILABLE", "辅助规则暂不可用", "SYSTEM", "MEDIUM", "HOLD",
                UNAVAILABLE, "自动筛查暂不可用，已转人工复核");
        return new ScanResult(UNAVAILABLE, "MEDIUM", true, List.of(hit), true);
    }

    private String serialize(List<Hit> hits) {
        try {
            return objectMapper.writeValueAsString(hits == null ? List.of() : hits);
        } catch (Exception e) {
            log.warn("辅助扫描命中 JSON 序列化失败 error={}", e.getClass().getSimpleName());
            return "[]";
        }
    }

    private String sanitizeEvidence(String code, String matched) {
        if (matched == null) {
            return null;
        }
        String text = matched.replaceAll("\\s+", " ").trim();
        if ("CONTACT_PHONE".equalsIgnoreCase(code)) {
            String digits = text.replaceAll("[^0-9]", "");
            if (digits.length() >= 7) {
                return digits.substring(0, 3) + "****" + digits.substring(digits.length() - 2);
            }
            return "****";
        }
        return text.length() <= MAX_EVIDENCE ? text : text.substring(0, MAX_EVIDENCE);
    }

    private String maxRisk(String current, String candidate) {
        if (candidate == null) {
            return current;
        }
        int a = riskRank(current);
        int b = riskRank(candidate);
        return b > a ? upper(candidate) : current;
    }

    private int riskRank(String risk) {
        if (risk == null) {
            return 0;
        }
        return switch (risk.trim().toUpperCase()) {
            case "HIGH" -> 3;
            case "MEDIUM" -> 2;
            case "LOW" -> 1;
            default -> 0;
        };
    }

    private String upper(String value) {
        return value == null ? null : value.trim().toUpperCase();
    }

    /** 一次评估结果：规则版本、最高风险、是否转待审、命中明细、是否故障兜底。 */
    public record ScanResult(String rulesetVersion, String riskLevel, boolean hold,
                             List<Hit> hits, boolean unavailable) {
    }

    /** 写入 hits_json 的命中明细（与前端 VO 同字段）。 */
    public record Hit(String code, String name, String category, String severity,
                      String actionHint, String ruleVersion, String evidence) {
    }
}
