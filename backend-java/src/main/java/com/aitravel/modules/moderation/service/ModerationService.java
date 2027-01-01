package com.aitravel.modules.moderation.service;

import com.aitravel.common.api.ErrorCode;
import com.aitravel.common.api.PageResult;
import com.aitravel.common.exception.BizException;
import com.aitravel.common.web.CurrentUser;
import com.aitravel.modules.community.entity.CommunityArticle;
import com.aitravel.modules.community.entity.CommunityComment;
import com.aitravel.modules.community.mapper.CommunityArticleMapper;
import com.aitravel.modules.community.mapper.CommunityCommentMapper;
import com.aitravel.modules.moderation.dto.AppealAdminVO;
import com.aitravel.modules.moderation.dto.AppealCreateRequest;
import com.aitravel.modules.moderation.dto.AppealReviewRequest;
import com.aitravel.modules.moderation.dto.CommunityAppealVO;
import com.aitravel.modules.moderation.dto.ModerationActionVO;
import com.aitravel.modules.moderation.dto.ModerationAuditVO;
import com.aitravel.modules.moderation.dto.ReportAdminVO;
import com.aitravel.modules.moderation.dto.ReportCreateRequest;
import com.aitravel.modules.moderation.dto.ReportVO;
import com.aitravel.modules.moderation.dto.ResolveReportRequest;
import com.aitravel.modules.moderation.entity.CommunityAppeal;
import com.aitravel.modules.moderation.entity.CommunityReport;
import com.aitravel.modules.moderation.entity.ModerationAction;
import com.aitravel.modules.moderation.entity.ModerationAuditLog;
import com.aitravel.modules.moderation.mapper.CommunityAppealMapper;
import com.aitravel.modules.moderation.mapper.CommunityReportMapper;
import com.aitravel.modules.moderation.mapper.ModerationActionMapper;
import com.aitravel.modules.moderation.mapper.ModerationAuditLogMapper;
import com.aitravel.modules.notification.service.NotificationService;
import com.aitravel.modules.user.entity.User;
import com.aitravel.modules.user.mapper.UserMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * M4-1 S2-3 社区举报、申诉与审核记录。
 *
 * <p>权限来自本次请求刚查库的 {@link CurrentUser#requireUser()}；所有状态写入与审核记录/处置记录同事务。
 * 审核员/管理员可以处理举报与复核申诉，但必须回避涉及本人内容或本人经手处置的案件；
 * 用户侧与审核侧 VO 均不返回举报人身份。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ModerationService {

    private static final long MAX_PAGE_SIZE = 50;
    private static final int MAX_DETAIL = 500;
    private static final int MAX_NOTE = 300;
    private static final String ALL = "ALL";
    private static final String ARTICLE = CommunityReport.TARGET_ARTICLE;
    private static final String COMMENT = CommunityReport.TARGET_COMMENT;

    private static final Map<String, ReasonSpec> REASONS = Map.ofEntries(
            Map.entry(CommunityReport.REASON_ILLEGAL, new ReasonSpec("违法或危险行为", CommunityReport.RISK_HIGH)),
            Map.entry(CommunityReport.REASON_PORNOGRAPHY, new ReasonSpec("色情低俗", CommunityReport.RISK_HIGH)),
            Map.entry(CommunityReport.REASON_VIOLENCE, new ReasonSpec("暴力、自伤或恐怖内容", CommunityReport.RISK_HIGH)),
            Map.entry(CommunityReport.REASON_PRIVACY, new ReasonSpec("泄露个人隐私", CommunityReport.RISK_HIGH)),
            Map.entry(CommunityReport.REASON_FRAUD_AD, new ReasonSpec("广告诈骗或站外导流", CommunityReport.RISK_MEDIUM)),
            Map.entry(CommunityReport.REASON_FALSE_INFO, new ReasonSpec("不实信息", CommunityReport.RISK_MEDIUM)),
            Map.entry(CommunityReport.REASON_INFRINGEMENT, new ReasonSpec("侵权内容", CommunityReport.RISK_MEDIUM)),
            Map.entry(CommunityReport.REASON_AI_LABEL_MISSING, new ReasonSpec("AI 辅助内容缺少标识", CommunityReport.RISK_LOW)),
            Map.entry(CommunityReport.REASON_OTHER, new ReasonSpec("其他", CommunityReport.RISK_LOW)));

    private static final Set<String> REPORT_STATUSES = Set.of(
            CommunityReport.PENDING, CommunityReport.RESOLVED, CommunityReport.DISMISSED);
    private static final Set<String> RESOLVE_DECISIONS = Set.of(
            CommunityReport.DECISION_DISMISS, CommunityReport.DECISION_REMOVE_COMMENT,
            CommunityReport.DECISION_TAKEDOWN_ARTICLE);
    private static final Set<String> APPEAL_STATUSES = Set.of(
            CommunityAppeal.PENDING_REVIEW, CommunityAppeal.UPHELD, CommunityAppeal.OVERTURNED);
    private static final Set<String> APPEAL_DECISIONS = Set.of(
            CommunityAppeal.DECISION_UPHOLD, CommunityAppeal.DECISION_OVERTURN);
    private static final Set<String> AUDIT_ACTIONS = Set.of(
            ModerationAuditLog.ARTICLE_APPROVE, ModerationAuditLog.ARTICLE_REJECT,
            ModerationAuditLog.ARTICLE_TAKEDOWN, ModerationAuditLog.ARTICLE_RESTORE,
            ModerationAuditLog.COMMENT_APPROVE, ModerationAuditLog.COMMENT_REMOVE,
            ModerationAuditLog.COMMENT_RESTORE,
            ModerationAuditLog.REPORT_DISMISS, ModerationAuditLog.REPORT_RESOLVE,
            ModerationAuditLog.APPEAL_REVIEW);
    private static final Set<String> AUDIT_TARGET_TYPES = Set.of(
            ModerationAuditLog.TARGET_ARTICLE, ModerationAuditLog.TARGET_COMMENT,
            ModerationAuditLog.TARGET_REPORT, ModerationAuditLog.TARGET_APPEAL);

    private final CommunityReportMapper reportMapper;
    private final ModerationActionMapper actionMapper;
    private final CommunityAppealMapper appealMapper;
    private final ModerationAuditLogMapper auditLogMapper;
    private final CommunityArticleMapper articleMapper;
    private final CommunityCommentMapper commentMapper;
    private final UserMapper userMapper;
    private final ModerationRecorder recorder;
    private final NotificationService notificationService;

    // ---------------- 用户：举报 ----------------

    @Transactional(rollbackFor = Exception.class)
    public ReportVO createReport(ReportCreateRequest req) {
        User actor = requireLogin();
        String targetType = upper(req.getTargetType());
        if (!ARTICLE.equals(targetType) && !COMMENT.equals(targetType)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "targetType 只能是 ARTICLE 或 COMMENT");
        }
        if (req.getTargetId() == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "targetId 不能为空");
        }
        String reasonCode = upper(req.getReasonCode());
        ReasonSpec spec = reasonCode == null ? null : REASONS.get(reasonCode);
        if (spec == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "举报类型不合法");
        }
        String detail = req.getDetail() == null ? "" : req.getDetail().trim().replace("\u0000", "");
        if (detail.length() > MAX_DETAIL) {
            throw new BizException(ErrorCode.BAD_REQUEST, "补充说明最多 500 个字符");
        }
        if (CommunityReport.REASON_OTHER.equals(reasonCode) && detail.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "选择「其他」时请填写补充说明");
        }

        Long articleId;
        Long targetUserId;
        if (ARTICLE.equals(targetType)) {
            CommunityArticle article = articleMapper.selectRawById(req.getTargetId());
            if (article == null || isDeleted(article.getDeleted())
                    || Integer.valueOf(1).equals(article.getPendingDeletion())
                    || !CommunityArticle.PUBLISHED.equals(article.getStatus())) {
                throw new BizException(ErrorCode.COMMUNITY_REPORT_TARGET_INVALID);
            }
            articleId = article.getId();
            targetUserId = article.getUserId();
        } else {
            CommunityComment comment = commentMapper.selectRawById(req.getTargetId());
            if (!isCommentPublished(comment)) {
                throw new BizException(ErrorCode.COMMUNITY_REPORT_TARGET_INVALID);
            }
            CommunityArticle article = articleMapper.selectRawById(comment.getArticleId());
            if (article == null || isDeleted(article.getDeleted())
                    || !CommunityArticle.PUBLISHED.equals(article.getStatus())) {
                throw new BizException(ErrorCode.COMMUNITY_REPORT_TARGET_INVALID);
            }
            articleId = article.getId();
            targetUserId = comment.getUserId();
        }

        LocalDateTime now = LocalDateTime.now();
        CommunityReport report = new CommunityReport();
        report.setReporterId(actor.getId());
        report.setTargetType(targetType);
        report.setTargetId(req.getTargetId());
        report.setArticleId(articleId);
        report.setTargetUserId(targetUserId);
        report.setReasonCode(reasonCode);
        report.setDetail(detail);
        report.setRiskLevel(spec.risk());
        report.setStatus(CommunityReport.PENDING);
        report.setActiveKey(actor.getId() + ":" + targetType + ":" + req.getTargetId());
        report.setCreateTime(now);
        report.setUpdateTime(now);
        try {
            reportMapper.insert(report);
        } catch (DuplicateKeyException e) {
            throw new BizException(ErrorCode.COMMUNITY_REPORT_DUPLICATE);
        }
        log.info("社区举报创建 reportId={} targetType={} targetId={} reason={} risk={}",
                report.getId(), targetType, req.getTargetId(), reasonCode, spec.risk());
        return toReportVO(report, loadUsers(List.of(targetUserId)));
    }

    @Transactional(readOnly = true)
    public PageResult<ReportVO> myReports(long page, long size, String status) {
        User actor = requireLogin();
        long safePage = Math.max(page, 1);
        long safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        var query = Wrappers.<CommunityReport>lambdaQuery()
                .eq(CommunityReport::getReporterId, actor.getId());
        String normalized = upper(status);
        if (normalized != null && !normalized.isEmpty()) {
            if (!REPORT_STATUSES.contains(normalized)) {
                throw new BizException(ErrorCode.BAD_REQUEST, "举报状态不合法");
            }
            query.eq(CommunityReport::getStatus, normalized);
        }
        query.orderByDesc(CommunityReport::getCreateTime).orderByDesc(CommunityReport::getId);
        IPage<CommunityReport> result = reportMapper.selectPage(new Page<>(safePage, safeSize), query);
        Map<Long, User> users = loadUsers(reportUserIds(result.getRecords()));
        List<ReportVO> vos = result.getRecords().stream().map(r -> toReportVO(r, users)).toList();
        return PageResult.of(vos, result.getTotal(), safePage, safeSize);
    }

    // ---------------- 审核员：举报队列与处置 ----------------

    @Transactional(readOnly = true)
    public PageResult<ReportAdminVO> adminReports(long page, long size, String status, String targetType) {
        User actor = requireReviewer();
        long safePage = Math.max(page, 1);
        long safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        String statusNorm = upper(status);
        if (statusNorm == null || statusNorm.isEmpty()) {
            statusNorm = CommunityReport.PENDING;
        }
        boolean all = ALL.equals(statusNorm);
        if (!all && !REPORT_STATUSES.contains(statusNorm)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "举报状态不合法");
        }
        String typeNorm = upper(targetType);
        if (typeNorm != null && typeNorm.isEmpty()) {
            typeNorm = null;
        }
        if (typeNorm != null && !ARTICLE.equals(typeNorm) && !COMMENT.equals(typeNorm)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "targetType 只能是 ARTICLE 或 COMMENT");
        }
        var query = Wrappers.<CommunityReport>lambdaQuery();
        if (!all) {
            query.eq(CommunityReport::getStatus, statusNorm);
        }
        if (typeNorm != null) {
            query.eq(CommunityReport::getTargetType, typeNorm);
        }
        if (!all && CommunityReport.PENDING.equals(statusNorm)) {
            query.last("ORDER BY FIELD(risk_level,'HIGH','MEDIUM','LOW'), create_time ASC, id ASC");
        } else {
            query.orderByDesc(CommunityReport::getCreateTime).orderByDesc(CommunityReport::getId);
        }
        IPage<CommunityReport> result = reportMapper.selectPage(new Page<>(safePage, safeSize), query);
        Map<Long, User> users = loadUsers(reportUserIds(result.getRecords()));
        List<ReportAdminVO> vos = result.getRecords().stream()
                .map(r -> toAdminReportVO(r, actor, users)).toList();
        return PageResult.of(vos, result.getTotal(), safePage, safeSize);
    }

    @Transactional(rollbackFor = Exception.class)
    public ReportAdminVO resolveReport(Long reportId, ResolveReportRequest req) {
        User actor = requireReviewer();
        String decision = upper(req.getDecision());
        if (decision == null || !RESOLVE_DECISIONS.contains(decision)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "decision 只能是 DISMISS、REMOVE_COMMENT 或 TAKEDOWN_ARTICLE");
        }
        String note = requiredText(req.getNote(), MAX_NOTE, "处理说明不能为空");
        // 只锁本次处理的单条举报：同一举报并发处理由行锁串行，第二个请求看到终态后返回 409。
        // 其余同目标待处理举报在处置成功后用条件更新自动关闭；并发已被他人处理的跳过即可，
        // 避免“先锁多条举报再互相等待”的死锁窗口。
        CommunityReport chosen = reportMapper.lockById(reportId);
        if (chosen == null) {
            throw new BizException(ErrorCode.COMMUNITY_REPORT_NOT_FOUND);
        }
        if (!CommunityReport.PENDING.equals(chosen.getStatus())) {
            throw new BizException(ErrorCode.COMMUNITY_REPORT_STATE_INVALID);
        }
        TargetContext initialTarget = loadTarget(chosen.getTargetType(), chosen.getTargetId(), chosen.getArticleId());
        assertNotInvolvedInReport(actor, chosen, initialTarget);
        LocalDateTime now = LocalDateTime.now();
        String detail = "decision=" + decision + "; reasonCode=" + chosen.getReasonCode();

        if (CommunityReport.DECISION_DISMISS.equals(decision)) {
            updateReportTerminal(chosen.getId(), CommunityReport.DISMISSED, CommunityReport.DECISION_DISMISS,
                    note, actor.getId(), now);
            recorder.audit(actor.getId(), ModerationAuditLog.REPORT_DISMISS, ModerationAuditLog.TARGET_REPORT,
                    chosen.getId(), chosen.getArticleId(), chosen.getTargetUserId(), note,
                    CommunityReport.PENDING, CommunityReport.DISMISSED, detail);
            notificationService.communityReportResult(chosen.getReporterId(), chosen.getId(),
                    CommunityReport.DECISION_DISMISS, note);
        } else if (CommunityReport.DECISION_REMOVE_COMMENT.equals(decision)) {
            if (!COMMENT.equals(chosen.getTargetType())) {
                throw new BizException(ErrorCode.BAD_REQUEST, "只有评论举报可以执行删除评论");
            }
            TargetContext target = loadTarget(COMMENT, chosen.getTargetId(), chosen.getArticleId());
            if (!isCommentActionable(target)) {
                throw new BizException(ErrorCode.MODERATION_TARGET_STATE_INVALID,
                        "评论已删除或文章当前不可见，只能不受理");
            }
            int removed = commentMapper.softDeleteById(chosen.getTargetId(), now);
            if (removed != 1) {
                throw new BizException(ErrorCode.MODERATION_TARGET_STATE_INVALID);
            }
            articleMapper.changeCommentCount(target.article().getId(), -1);
            ModerationAction action = recorder.createAction(ModerationAction.COMMENT_REMOVE, COMMENT,
                    chosen.getTargetId(), chosen.getArticleId(), chosen.getTargetUserId(), actor.getId(),
                    ModerationAction.ORIGIN_REPORT, chosen.getId(), note,
                    CommunityComment.PUBLISHED, ModerationAction.AFTER_REMOVED, now);
            recorder.audit(actor.getId(), ModerationAuditLog.COMMENT_REMOVE, ModerationAuditLog.TARGET_COMMENT,
                    chosen.getTargetId(), chosen.getArticleId(), chosen.getTargetUserId(), note,
                    CommunityComment.PUBLISHED, ModerationAction.AFTER_REMOVED,
                    "origin=REPORT; reportId=" + chosen.getId() + "; actionId=" + action.getId());
            updateReportTerminal(chosen.getId(), CommunityReport.RESOLVED,
                    CommunityReport.DECISION_REMOVE_COMMENT, note, actor.getId(), now);
            recorder.audit(actor.getId(), ModerationAuditLog.REPORT_RESOLVE, ModerationAuditLog.TARGET_REPORT,
                    chosen.getId(), chosen.getArticleId(), chosen.getTargetUserId(), note,
                    CommunityReport.PENDING, CommunityReport.RESOLVED, detail);
            notificationService.communityReportResult(chosen.getReporterId(), chosen.getId(),
                    CommunityReport.DECISION_REMOVE_COMMENT, note);
            notificationService.communityCommentRemoved(chosen.getTargetUserId(), chosen.getTargetId(),
                    chosen.getArticleId(), target.article() == null ? null : target.article().getTitle(), note);
            closeOtherPending(chosen, CommunityReport.DECISION_REMOVE_COMMENT, actor.getId(), now);
        } else {
            if (!ARTICLE.equals(chosen.getTargetType())) {
                throw new BizException(ErrorCode.BAD_REQUEST, "只有文章举报可以执行下架文章");
            }
            CommunityArticle article = articleMapper.selectRawById(chosen.getTargetId());
            if (article == null || isDeleted(article.getDeleted())
                    || !CommunityArticle.PUBLISHED.equals(article.getStatus())) {
                throw new BizException(ErrorCode.MODERATION_TARGET_STATE_INVALID,
                        "文章已下架或已删除，只能不受理");
            }
            int updated = articleMapper.takedownIfPublished(chosen.getTargetId(), actor.getId(), note, now);
            if (updated != 1) {
                throw new BizException(ErrorCode.MODERATION_TARGET_STATE_INVALID);
            }
            ModerationAction action = recorder.createAction(ModerationAction.ARTICLE_TAKEDOWN, ARTICLE,
                    chosen.getTargetId(), chosen.getTargetId(), chosen.getTargetUserId(), actor.getId(),
                    ModerationAction.ORIGIN_REPORT, chosen.getId(), note,
                    ModerationAction.BEFORE_PUBLISHED, ModerationAction.AFTER_ARCHIVED, now);
            recorder.audit(actor.getId(), ModerationAuditLog.ARTICLE_TAKEDOWN, ModerationAuditLog.TARGET_ARTICLE,
                    chosen.getTargetId(), chosen.getTargetId(), chosen.getTargetUserId(), note,
                    ModerationAction.BEFORE_PUBLISHED, ModerationAction.AFTER_ARCHIVED,
                    "origin=REPORT; reportId=" + chosen.getId() + "; actionId=" + action.getId());
            updateReportTerminal(chosen.getId(), CommunityReport.RESOLVED,
                    CommunityReport.DECISION_TAKEDOWN_ARTICLE, note, actor.getId(), now);
            recorder.audit(actor.getId(), ModerationAuditLog.REPORT_RESOLVE, ModerationAuditLog.TARGET_REPORT,
                    chosen.getId(), chosen.getArticleId(), chosen.getTargetUserId(), note,
                    CommunityReport.PENDING, CommunityReport.RESOLVED, detail);
            notificationService.communityReportResult(chosen.getReporterId(), chosen.getId(),
                    CommunityReport.DECISION_TAKEDOWN_ARTICLE, note);
            notificationService.communityArticleTakedown(chosen.getTargetUserId(), chosen.getTargetId(),
                    article.getTitle(), note);
            closeOtherPending(chosen, CommunityReport.DECISION_TAKEDOWN_ARTICLE, actor.getId(), now);
        }
        log.info("社区举报处理完成 reportId={} decision={} actorId={}", reportId, decision, actor.getId());
        CommunityReport updated = reportMapper.selectById(reportId);
        return toAdminReportVO(updated, actor, loadUsers(reportUserIds(List.of(updated))));
    }

    // ---------------- 用户：申诉 ----------------

    @Transactional(readOnly = true)
    public List<ModerationActionVO> eligibleAppeals() {
        User actor = requireLogin();
        LocalDateTime now = LocalDateTime.now();
        List<ModerationAction> candidates = actionMapper.selectAppealCandidates(actor.getId(), now);
        List<ModerationAction> eligible = candidates.stream()
                .filter(this::isActionCurrentlyDisposed)
                .limit(MAX_PAGE_SIZE)
                .toList();
        Map<Long, User> users = loadUsers(eligible.stream().map(ModerationAction::getTargetUserId).toList());
        return eligible.stream().map(a -> toActionVO(a, users)).toList();
    }

    @Transactional(rollbackFor = Exception.class)
    public CommunityAppealVO createAppeal(AppealCreateRequest req) {
        User actor = requireLogin();
        if (req.getActionId() == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "actionId 不能为空");
        }
        String reason = requiredText(req.getReason(), MAX_DETAIL, "申诉说明不能为空");
        ModerationAction action = actionMapper.selectById(req.getActionId());
        if (action == null) {
            throw new BizException(ErrorCode.MODERATION_ACTION_NOT_FOUND);
        }
        if (!Objects.equals(action.getTargetUserId(), actor.getId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "只能由被处置内容作者本人提交申诉");
        }
        if (action.getAppealable() == null || action.getAppealable() != 1) {
            throw new BizException(ErrorCode.COMMUNITY_APPEAL_STATE_INVALID, "该处置不支持申诉");
        }
        LocalDateTime now = LocalDateTime.now();
        if (action.getAppealDeadline() == null || now.isAfter(action.getAppealDeadline())) {
            throw new BizException(ErrorCode.COMMUNITY_APPEAL_DEADLINE_EXPIRED);
        }
        if (appealMapper.selectByActionId(action.getId()) != null) {
            throw new BizException(ErrorCode.COMMUNITY_APPEAL_ALREADY_EXISTS);
        }
        if (!isActionCurrentlyDisposed(action)) {
            throw new BizException(ErrorCode.MODERATION_TARGET_STATE_INVALID, "内容已不在被处置状态，无需申诉");
        }
        CommunityAppeal appeal = new CommunityAppeal();
        appeal.setActionId(action.getId());
        appeal.setAppellantId(actor.getId());
        appeal.setArticleId(action.getArticleId());
        appeal.setTargetType(action.getTargetType());
        appeal.setTargetId(action.getTargetId());
        appeal.setReason(reason);
        appeal.setStatus(CommunityAppeal.PENDING_REVIEW);
        appeal.setCreateTime(now);
        appeal.setUpdateTime(now);
        try {
            appealMapper.insert(appeal);
        } catch (DuplicateKeyException e) {
            throw new BizException(ErrorCode.COMMUNITY_APPEAL_ALREADY_EXISTS);
        }
        log.info("社区申诉提交 appealId={} actionId={} appellantId={}",
                appeal.getId(), action.getId(), actor.getId());
        return toUserAppealVO(appeal, action);
    }

    @Transactional(readOnly = true)
    public PageResult<CommunityAppealVO> myAppeals(long page, long size) {
        User actor = requireLogin();
        long safePage = Math.max(page, 1);
        long safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        var query = Wrappers.<CommunityAppeal>lambdaQuery()
                .eq(CommunityAppeal::getAppellantId, actor.getId())
                .orderByDesc(CommunityAppeal::getCreateTime).orderByDesc(CommunityAppeal::getId);
        IPage<CommunityAppeal> result = appealMapper.selectPage(new Page<>(safePage, safeSize), query);
        Map<Long, ModerationAction> actions = loadActions(result.getRecords().stream()
                .map(CommunityAppeal::getActionId).toList());
        List<CommunityAppealVO> vos = result.getRecords().stream()
                .map(a -> toUserAppealVO(a, actions.get(a.getActionId()))).toList();
        return PageResult.of(vos, result.getTotal(), safePage, safeSize);
    }

    // ---------------- 审核员：申诉复核 ----------------

    @Transactional(readOnly = true)
    public PageResult<AppealAdminVO> adminAppeals(long page, long size, String status) {
        User reviewer = requireReviewer();
        long safePage = Math.max(page, 1);
        long safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        String statusNorm = upper(status);
        if (statusNorm == null || statusNorm.isEmpty()) {
            statusNorm = CommunityAppeal.PENDING_REVIEW;
        }
        boolean all = ALL.equals(statusNorm);
        if (!all && !APPEAL_STATUSES.contains(statusNorm)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "申诉状态不合法");
        }
        var query = Wrappers.<CommunityAppeal>lambdaQuery();
        if (!all) {
            query.eq(CommunityAppeal::getStatus, statusNorm);
        }
        if (!all && CommunityAppeal.PENDING_REVIEW.equals(statusNorm)) {
            query.orderByAsc(CommunityAppeal::getCreateTime).orderByAsc(CommunityAppeal::getId);
        } else {
            query.orderByDesc(CommunityAppeal::getCreateTime).orderByDesc(CommunityAppeal::getId);
        }
        IPage<CommunityAppeal> result = appealMapper.selectPage(new Page<>(safePage, safeSize), query);
        Map<Long, ModerationAction> actions = loadActions(result.getRecords().stream()
                .map(CommunityAppeal::getActionId).toList());
        Set<Long> userIds = new HashSet<>();
        for (CommunityAppeal a : result.getRecords()) {
            addIfNotNull(userIds, a.getAppellantId());
            addIfNotNull(userIds, a.getReviewerId());
        }
        for (ModerationAction action : actions.values()) {
            addIfNotNull(userIds, action.getActorId());
            addIfNotNull(userIds, action.getTargetUserId());
        }
        Map<Long, User> users = loadUsers(userIds);
        List<AppealAdminVO> vos = new ArrayList<>();
        for (CommunityAppeal appeal : result.getRecords()) {
            ModerationAction action = actions.get(appeal.getActionId());
            TargetContext target = loadTarget(appeal.getTargetType(), appeal.getTargetId(),
                    action == null ? appeal.getArticleId() : action.getArticleId());
            vos.add(toAdminAppealVO(appeal, reviewer, action, target, users));
        }
        return PageResult.of(vos, result.getTotal(), safePage, safeSize);
    }

    @Transactional(rollbackFor = Exception.class)
    public AppealAdminVO reviewAppeal(Long appealId, AppealReviewRequest req) {
        User reviewer = requireReviewer();
        String decision = upper(req.getDecision());
        if (decision == null || !APPEAL_DECISIONS.contains(decision)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "decision 只能是 UPHOLD 或 OVERTURN");
        }
        String note = requiredText(req.getNote(), MAX_NOTE, "复核说明不能为空");
        CommunityAppeal appeal = appealMapper.lockById(appealId);
        if (appeal == null) {
            throw new BizException(ErrorCode.COMMUNITY_APPEAL_NOT_FOUND);
        }
        if (!CommunityAppeal.PENDING_REVIEW.equals(appeal.getStatus())) {
            throw new BizException(ErrorCode.COMMUNITY_APPEAL_STATE_INVALID);
        }
        ModerationAction action = actionMapper.selectById(appeal.getActionId());
        if (action == null) {
            throw new BizException(ErrorCode.MODERATION_ACTION_NOT_FOUND);
        }
        TargetContext target = loadTarget(appeal.getTargetType(), appeal.getTargetId(),
                action.getArticleId());
        assertNotInvolvedInAppeal(reviewer, appeal, action, target);
        LocalDateTime now = LocalDateTime.now();
        boolean overturn = CommunityAppeal.DECISION_OVERTURN.equals(decision);
        String finalStatus = overturn ? CommunityAppeal.OVERTURNED : CommunityAppeal.UPHELD;

        if (overturn) {
            if (ARTICLE.equals(appeal.getTargetType())) {
                int restored = articleMapper.restoreArchivedToPublished(appeal.getTargetId(), now);
                if (restored != 1) {
                    throw new BizException(ErrorCode.MODERATION_TARGET_STATE_INVALID,
                            "文章当前状态不可恢复，只能维持原处置");
                }
                recorder.audit(reviewer.getId(), ModerationAuditLog.ARTICLE_RESTORE,
                        ModerationAuditLog.TARGET_ARTICLE, appeal.getTargetId(), appeal.getTargetId(),
                        action.getTargetUserId(), note, ModerationAction.AFTER_ARCHIVED,
                        ModerationAction.BEFORE_PUBLISHED,
                        "appealId=" + appeal.getId() + "; actionId=" + action.getId());
            } else {
                int restored = commentMapper.restoreRemovedById(appeal.getTargetId(), now);
                if (restored != 1) {
                    throw new BizException(ErrorCode.MODERATION_TARGET_STATE_INVALID,
                            "评论当前状态不可恢复，只能维持原处置");
                }
                if (target.article() != null && !isDeleted(target.article().getDeleted())) {
                    articleMapper.changeCommentCount(target.article().getId(), 1);
                }
                recorder.audit(reviewer.getId(), ModerationAuditLog.COMMENT_RESTORE,
                        ModerationAuditLog.TARGET_COMMENT, appeal.getTargetId(), appeal.getArticleId(),
                        action.getTargetUserId(), note, ModerationAction.AFTER_REMOVED,
                        CommunityComment.PUBLISHED,
                        "appealId=" + appeal.getId() + "; actionId=" + action.getId());
            }
        }

        int updated = appealMapper.update(null, Wrappers.<CommunityAppeal>lambdaUpdate()
                .eq(CommunityAppeal::getId, appealId)
                .eq(CommunityAppeal::getStatus, CommunityAppeal.PENDING_REVIEW)
                .set(CommunityAppeal::getStatus, finalStatus)
                .set(CommunityAppeal::getReviewerId, reviewer.getId())
                .set(CommunityAppeal::getReviewNote, note)
                .set(CommunityAppeal::getReviewedAt, now)
                .set(CommunityAppeal::getUpdateTime, now));
        if (updated != 1) {
            throw new BizException(ErrorCode.COMMUNITY_APPEAL_STATE_INVALID);
        }
        recorder.audit(reviewer.getId(), ModerationAuditLog.APPEAL_REVIEW, ModerationAuditLog.TARGET_APPEAL,
                appealId, appeal.getArticleId(), appeal.getAppellantId(), note,
                CommunityAppeal.PENDING_REVIEW, finalStatus,
                "actionId=" + action.getId() + "; decision=" + decision);
        String appealArticleTitle = articleTitle(target.article(), appeal.getArticleId());
        notificationService.communityAppealResult(appeal.getAppellantId(), appealId, appealArticleTitle,
                appeal.getArticleId(), overturn, note);
        if (overturn) {
            if (ARTICLE.equals(appeal.getTargetType())) {
                notificationService.communityArticleRestored(action.getTargetUserId(), appeal.getTargetId(),
                        appealArticleTitle);
            } else {
                notificationService.communityCommentRestored(action.getTargetUserId(), appeal.getTargetId(),
                        appeal.getArticleId(), appealArticleTitle);
            }
        }
        log.info("社区申诉复核 appealId={} decision={} reviewerId={}", appealId, decision, reviewer.getId());
        CommunityAppeal refreshed = appealMapper.selectById(appealId);
        TargetContext refreshedTarget = loadTarget(refreshed.getTargetType(), refreshed.getTargetId(),
                refreshed.getArticleId());
        Set<Long> ids = new HashSet<>();
        addIfNotNull(ids, refreshed.getAppellantId());
        addIfNotNull(ids, refreshed.getReviewerId());
        addIfNotNull(ids, action.getActorId());
        addIfNotNull(ids, action.getTargetUserId());
        return toAdminAppealVO(refreshed, reviewer, action, refreshedTarget, loadUsers(ids));
    }

    // ---------------- 审核员：审核记录 ----------------

    @Transactional(readOnly = true)
    public PageResult<ModerationAuditVO> moderationAudit(long page, long size, String action, String targetType) {
        requireReviewer();
        long safePage = Math.max(page, 1);
        long safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        String actionNorm = upper(action);
        if (actionNorm != null && actionNorm.isEmpty()) {
            actionNorm = null;
        }
        if (actionNorm != null && !AUDIT_ACTIONS.contains(actionNorm)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "审核动作不合法");
        }
        String typeNorm = upper(targetType);
        if (typeNorm != null && typeNorm.isEmpty()) {
            typeNorm = null;
        }
        if (typeNorm != null && !AUDIT_TARGET_TYPES.contains(typeNorm)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "审核对象类型不合法");
        }
        long total = auditLogMapper.count(actionNorm, typeNorm);
        List<ModerationAuditLog> rows = auditLogMapper.selectPage(actionNorm, typeNorm,
                (safePage - 1) * safeSize, safeSize);
        Set<Long> userIds = new HashSet<>();
        for (ModerationAuditLog row : rows) {
            addIfNotNull(userIds, row.getActorId());
            addIfNotNull(userIds, row.getTargetUserId());
        }
        Map<Long, User> users = loadUsers(userIds);
        List<ModerationAuditVO> vos = rows.stream().map(r -> {
            ModerationAuditVO vo = new ModerationAuditVO();
            vo.setId(r.getId());
            vo.setActorId(r.getActorId());
            vo.setActorName(displayName(users.get(r.getActorId())));
            vo.setAction(r.getAction());
            vo.setTargetType(r.getTargetType());
            vo.setTargetId(r.getTargetId());
            vo.setArticleId(r.getArticleId());
            vo.setTargetUserId(r.getTargetUserId());
            vo.setTargetUserName(displayName(users.get(r.getTargetUserId())));
            vo.setReason(r.getReason());
            vo.setBeforeStatus(r.getBeforeStatus());
            vo.setAfterStatus(r.getAfterStatus());
            vo.setDetail(r.getDetail());
            vo.setTraceId(r.getTraceId());
            vo.setCreateTime(r.getCreateTime());
            return vo;
        }).toList();
        return PageResult.of(vos, total, safePage, safeSize);
    }

    // ---------------- 内部：权限与回避 ----------------

    private User requireLogin() {
        return CurrentUser.requireUser();
    }

    private User requireReviewer() {
        User user = CurrentUser.requireUser();
        String role = upper(user.getRole());
        if (user.getStatus() == null || user.getStatus() != 0
                || !("ADMIN".equals(role) || "COMMUNITY_MODERATOR".equals(role))) {
            throw new BizException(ErrorCode.FORBIDDEN, "需要审核员或管理员权限");
        }
        return user;
    }

    private void assertNotInvolvedInReport(User actor, CommunityReport report, TargetContext target) {
        String reason = reportBlockedReason(actor, report, target);
        if (reason != null) {
            throw new BizException(ErrorCode.MODERATION_CONFLICT_OF_INTEREST, reason);
        }
    }

    private String reportBlockedReason(User actor, CommunityReport report, TargetContext target) {
        Set<Long> involved = new HashSet<>();
        addIfNotNull(involved, report.getTargetUserId());
        if (target.article() != null) {
            addIfNotNull(involved, target.article().getUserId());
        }
        if (target.comment() != null) {
            addIfNotNull(involved, target.comment().getUserId());
        }
        return involved.contains(actor.getId()) ? "涉及本人内容，需由其他审核员处理" : null;
    }

    private void assertNotInvolvedInAppeal(User reviewer, CommunityAppeal appeal,
                                           ModerationAction action, TargetContext target) {
        Set<Long> involved = new HashSet<>();
        addIfNotNull(involved, action.getActorId());
        addIfNotNull(involved, action.getTargetUserId());
        addIfNotNull(involved, appeal.getAppellantId());
        if (target.article() != null) {
            addIfNotNull(involved, target.article().getUserId());
        }
        if (target.comment() != null) {
            addIfNotNull(involved, target.comment().getUserId());
        }
        if (involved.contains(reviewer.getId())) {
            throw new BizException(ErrorCode.MODERATION_CONFLICT_OF_INTEREST,
                    "不能复核涉及本人或本人经手处置的申诉");
        }
    }

    private String appealBlockedReason(User reviewer, CommunityAppeal appeal,
                                       ModerationAction action, TargetContext target) {
        if (!CommunityAppeal.PENDING_REVIEW.equals(appeal.getStatus())) {
            return null;
        }
        if (action == null) {
            return "处置记录缺失，无法复核";
        }
        Set<Long> involved = new HashSet<>();
        addIfNotNull(involved, action.getActorId());
        addIfNotNull(involved, action.getTargetUserId());
        addIfNotNull(involved, appeal.getAppellantId());
        if (target.article() != null) {
            addIfNotNull(involved, target.article().getUserId());
        }
        if (target.comment() != null) {
            addIfNotNull(involved, target.comment().getUserId());
        }
        return involved.contains(reviewer.getId())
                ? "涉及本人经手的处置或本人内容，需由其他审核员复核" : null;
    }

    // ---------------- 内部：状态与映射 ----------------

    private boolean isCommentActionable(TargetContext target) {
        CommunityComment comment = target.comment();
        CommunityArticle article = target.article();
        return isCommentPublished(comment)
                && article != null && !isDeleted(article.getDeleted())
                && CommunityArticle.PUBLISHED.equals(article.getStatus());
    }

    private boolean isActionCurrentlyDisposed(ModerationAction action) {
        if (action == null || action.getAppealable() == null || action.getAppealable() != 1) {
            return false;
        }
        if (ARTICLE.equals(action.getTargetType())) {
            CommunityArticle article = articleMapper.selectRawById(action.getTargetId());
            return article != null && !isDeleted(article.getDeleted())
                    && CommunityArticle.ARCHIVED.equals(article.getStatus());
        }
        if (COMMENT.equals(action.getTargetType())) {
            CommunityComment comment = commentMapper.selectRawById(action.getTargetId());
            return comment != null && (isDeleted(comment.getDeleted())
                    || CommunityComment.REJECTED.equals(comment.getStatus()));
        }
        return false;
    }

    private void updateReportTerminal(Long id, String status, String decision, String resolution,
                                      Long handledBy, LocalDateTime now) {
        if (tryUpdateReportTerminal(id, status, decision, resolution, handledBy, now) != 1) {
            throw new BizException(ErrorCode.COMMUNITY_REPORT_STATE_INVALID);
        }
    }

    private int tryUpdateReportTerminal(Long id, String status, String decision, String resolution,
                                        Long handledBy, LocalDateTime now) {
        return reportMapper.update(null, Wrappers.<CommunityReport>lambdaUpdate()
                .eq(CommunityReport::getId, id)
                .eq(CommunityReport::getStatus, CommunityReport.PENDING)
                .set(CommunityReport::getStatus, status)
                .set(CommunityReport::getDecision, decision)
                .set(CommunityReport::getResolution, resolution)
                .set(CommunityReport::getActiveKey, null)
                .set(CommunityReport::getHandledBy, handledBy)
                .set(CommunityReport::getHandledAt, now)
                .set(CommunityReport::getUpdateTime, now));
    }

    private void closeOtherPending(CommunityReport primary, String decision, Long actorId, LocalDateTime now) {
        List<CommunityReport> others = reportMapper.selectPendingByTarget(
                primary.getTargetType(), primary.getTargetId());
        for (CommunityReport other : others) {
            if (Objects.equals(other.getId(), primary.getId())) {
                continue;
            }
            String autoNote = "同一内容已在举报 #" + primary.getId() + " 的处理中完成处置";
            int updated = tryUpdateReportTerminal(other.getId(), CommunityReport.RESOLVED, decision,
                    autoNote, actorId, now);
            if (updated != 1) {
                // 已被其他审核员并发处理（如不受理）：跳过自动关闭，不阻断本次处置。
                continue;
            }
            recorder.audit(actorId, ModerationAuditLog.REPORT_RESOLVE, ModerationAuditLog.TARGET_REPORT,
                    other.getId(), other.getArticleId(), other.getTargetUserId(), autoNote,
                    CommunityReport.PENDING, CommunityReport.RESOLVED,
                    "decision=" + decision + "; autoClosedBy=" + primary.getId());
            notificationService.communityReportResult(other.getReporterId(), other.getId(), decision, autoNote);
        }
    }

    private TargetContext loadTarget(String targetType, Long targetId, Long articleIdHint) {
        if (ARTICLE.equals(targetType)) {
            return new TargetContext(articleMapper.selectRawById(targetId), null);
        }
        if (COMMENT.equals(targetType)) {
            CommunityComment comment = commentMapper.selectRawById(targetId);
            Long articleId = comment != null ? comment.getArticleId() : articleIdHint;
            CommunityArticle article = articleId == null ? null : articleMapper.selectRawById(articleId);
            return new TargetContext(article, comment);
        }
        return new TargetContext(null, null);
    }

    private String articleTitle(CommunityArticle article, Long articleId) {
        if (article != null && article.getTitle() != null && !article.getTitle().isBlank()) {
            return article.getTitle();
        }
        return articleId == null ? null : "文章 #" + articleId;
    }

    private String targetPreview(TargetContext target) {
        if (target.comment() != null) {
            return truncate(target.comment().getContent(), MAX_DETAIL);
        }
        CommunityArticle article = target.article();
        if (article == null) {
            return null;
        }
        if (article.getSummary() != null && !article.getSummary().isBlank()) {
            return truncate(article.getSummary().trim(), MAX_DETAIL);
        }
        return truncate(article.getContent(), MAX_DETAIL);
    }

    private String targetStatus(String targetType, TargetContext target) {
        if (ARTICLE.equals(targetType)) {
            CommunityArticle article = target.article();
            if (article == null) {
                return "MISSING";
            }
            return isDeleted(article.getDeleted()) ? "DELETED" : article.getStatus();
        }
        CommunityComment comment = target.comment();
        if (comment == null) {
            return "MISSING";
        }
        if (isDeleted(comment.getDeleted())) {
            return "REMOVED";
        }
        if (CommunityComment.REJECTED.equals(comment.getStatus())) {
            return "REJECTED";
        }
        if (CommunityComment.PENDING.equals(comment.getStatus())) {
            return "PENDING";
        }
        CommunityArticle article = target.article();
        if (article == null) {
            return "ARTICLE_MISSING";
        }
        if (isDeleted(article.getDeleted())) {
            return "ARTICLE_DELETED";
        }
        return "PUBLISHED";
    }

    /** V12 之前/单测旧数据 status 为 null 视为已发布；V12 之后数据库列非空。 */
    private boolean isCommentPublished(CommunityComment comment) {
        if (comment == null || isDeleted(comment.getDeleted())
                || Integer.valueOf(1).equals(comment.getPendingDeletion())) {
            return false;
        }
        return comment.getStatus() == null || CommunityComment.PUBLISHED.equals(comment.getStatus());
    }

    private boolean targetActionable(CommunityReport report, TargetContext target) {
        if (ARTICLE.equals(report.getTargetType())) {
            CommunityArticle article = target.article();
            return article != null && !isDeleted(article.getDeleted())
                    && CommunityArticle.PUBLISHED.equals(article.getStatus());
        }
        return isCommentActionable(target);
    }

    private ReportVO toReportVO(CommunityReport report, Map<Long, User> users) {
        ReportVO vo = new ReportVO();
        vo.setId(report.getId());
        vo.setTargetType(report.getTargetType());
        vo.setTargetId(report.getTargetId());
        vo.setArticleId(report.getArticleId());
        vo.setReasonCode(report.getReasonCode());
        vo.setDetail(report.getDetail());
        vo.setRiskLevel(report.getRiskLevel());
        vo.setStatus(report.getStatus());
        vo.setDecision(report.getDecision());
        vo.setResolution(report.getResolution());
        vo.setCreateTime(report.getCreateTime());
        vo.setHandledAt(report.getHandledAt());
        TargetContext target = loadTarget(report.getTargetType(), report.getTargetId(), report.getArticleId());
        vo.setArticleTitle(articleTitle(target.article(), report.getArticleId()));
        vo.setTargetPreview(targetPreview(target));
        vo.setTargetAuthorName(displayName(users.get(report.getTargetUserId())));
        return vo;
    }

    private ReportAdminVO toAdminReportVO(CommunityReport report, User actor, Map<Long, User> users) {
        ReportAdminVO vo = new ReportAdminVO();
        vo.setId(report.getId());
        vo.setTargetType(report.getTargetType());
        vo.setTargetId(report.getTargetId());
        vo.setArticleId(report.getArticleId());
        vo.setTargetAuthorId(report.getTargetUserId());
        vo.setTargetAuthorName(displayName(users.get(report.getTargetUserId())));
        vo.setReasonCode(report.getReasonCode());
        vo.setDetail(report.getDetail());
        vo.setRiskLevel(report.getRiskLevel());
        vo.setStatus(report.getStatus());
        vo.setDecision(report.getDecision());
        vo.setResolution(report.getResolution());
        vo.setHandledBy(report.getHandledBy());
        if (report.getHandledBy() != null) {
            vo.setHandledByName(displayName(users.get(report.getHandledBy())));
        }
        vo.setCreateTime(report.getCreateTime());
        vo.setHandledAt(report.getHandledAt());
        TargetContext target = loadTarget(report.getTargetType(), report.getTargetId(), report.getArticleId());
        vo.setArticleTitle(articleTitle(target.article(), report.getArticleId()));
        vo.setTargetPreview(targetPreview(target));
        vo.setTargetStatus(targetStatus(report.getTargetType(), target));
        vo.setTargetDeleted(ARTICLE.equals(report.getTargetType())
                ? target.article() == null || isDeleted(target.article().getDeleted())
                : target.comment() == null || isDeleted(target.comment().getDeleted()));
        vo.setTargetActionable(targetActionable(report, target));
        if (CommunityReport.PENDING.equals(report.getStatus())) {
            vo.setHandleBlockedReason(reportBlockedReason(actor, report, target));
        }
        return vo;
    }

    private ModerationActionVO toActionVO(ModerationAction action, Map<Long, User> users) {
        ModerationActionVO vo = new ModerationActionVO();
        vo.setId(action.getId());
        vo.setActionType(action.getActionType());
        vo.setTargetType(action.getTargetType());
        vo.setTargetId(action.getTargetId());
        vo.setArticleId(action.getArticleId());
        vo.setReason(action.getReason());
        vo.setCreateTime(action.getCreateTime());
        vo.setAppealDeadline(action.getAppealDeadline());
        TargetContext target = loadTarget(action.getTargetType(), action.getTargetId(), action.getArticleId());
        vo.setArticleTitle(articleTitle(target.article(), action.getArticleId()));
        vo.setTargetPreview(targetPreview(target));
        vo.setTargetAuthorName(displayName(users.get(action.getTargetUserId())));
        return vo;
    }

    private CommunityAppealVO toUserAppealVO(CommunityAppeal appeal, ModerationAction action) {
        CommunityAppealVO vo = new CommunityAppealVO();
        vo.setId(appeal.getId());
        vo.setActionId(appeal.getActionId());
        vo.setTargetType(appeal.getTargetType());
        vo.setTargetId(appeal.getTargetId());
        vo.setArticleId(appeal.getArticleId());
        vo.setReason(appeal.getReason());
        vo.setStatus(appeal.getStatus());
        vo.setReviewNote(appeal.getReviewNote());
        vo.setReviewedAt(appeal.getReviewedAt());
        vo.setCreateTime(appeal.getCreateTime());
        if (action != null) {
            vo.setActionType(action.getActionType());
            vo.setActionReason(action.getReason());
            vo.setAppealDeadline(action.getAppealDeadline());
        }
        TargetContext target = loadTarget(appeal.getTargetType(), appeal.getTargetId(), appeal.getArticleId());
        vo.setArticleTitle(articleTitle(target.article(), appeal.getArticleId()));
        vo.setTargetPreview(targetPreview(target));
        return vo;
    }

    private AppealAdminVO toAdminAppealVO(CommunityAppeal appeal, User reviewer, ModerationAction action,
                                          TargetContext target, Map<Long, User> users) {
        AppealAdminVO vo = new AppealAdminVO();
        vo.setId(appeal.getId());
        vo.setActionId(appeal.getActionId());
        vo.setArticleId(appeal.getArticleId());
        vo.setTargetType(appeal.getTargetType());
        vo.setTargetId(appeal.getTargetId());
        vo.setArticleTitle(articleTitle(target.article(), appeal.getArticleId()));
        vo.setTargetPreview(targetPreview(target));
        vo.setTargetStatus(targetStatus(appeal.getTargetType(), target));
        if (action != null) {
            vo.setTargetAuthorId(action.getTargetUserId());
            vo.setActionType(action.getActionType());
            vo.setActionReason(action.getReason());
            vo.setActionActorId(action.getActorId());
            vo.setActionActorName(displayName(users.get(action.getActorId())));
            vo.setActionCreateTime(action.getCreateTime());
            vo.setAppealDeadline(action.getAppealDeadline());
        } else {
            vo.setTargetAuthorId(appeal.getAppellantId());
        }
        vo.setAppellantId(appeal.getAppellantId());
        vo.setAppellantName(displayName(users.get(appeal.getAppellantId())));
        vo.setReason(appeal.getReason());
        vo.setStatus(appeal.getStatus());
        vo.setReviewerId(appeal.getReviewerId());
        if (appeal.getReviewerId() != null) {
            vo.setReviewerName(displayName(users.get(appeal.getReviewerId())));
        }
        vo.setReviewNote(appeal.getReviewNote());
        vo.setReviewedAt(appeal.getReviewedAt());
        vo.setCreateTime(appeal.getCreateTime());
        String blocked = appealBlockedReason(reviewer, appeal, action, target);
        vo.setReviewBlockedReason(blocked);
        vo.setCanReview(CommunityAppeal.PENDING_REVIEW.equals(appeal.getStatus())
                && action != null && blocked == null);
        return vo;
    }

    // ---------------- 内部：通用工具 ----------------

    private Map<Long, ModerationAction> loadActions(Collection<Long> ids) {
        Set<Long> clean = ids == null ? Set.of() : ids.stream().filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (clean.isEmpty()) {
            return Map.of();
        }
        return actionMapper.selectBatchIds(clean).stream()
                .collect(Collectors.toMap(ModerationAction::getId, a -> a));
    }

    private Map<Long, User> loadUsers(Collection<Long> ids) {
        Set<Long> clean = ids == null ? Set.of() : ids.stream().filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (clean.isEmpty()) {
            return Map.of();
        }
        Map<Long, User> users = new HashMap<>();
        for (User user : userMapper.selectBatchIds(clean)) {
            users.put(user.getId(), user);
        }
        return users;
    }

    private List<Long> reportUserIds(List<CommunityReport> reports) {
        List<Long> ids = new ArrayList<>();
        for (CommunityReport report : reports) {
            if (report.getTargetUserId() != null) {
                ids.add(report.getTargetUserId());
            }
            if (report.getHandledBy() != null) {
                ids.add(report.getHandledBy());
            }
        }
        return ids;
    }

    private void addIfNotNull(Collection<Long> target, Long id) {
        if (id != null) {
            target.add(id);
        }
    }

    private String displayName(User user) {
        if (user == null) {
            return "旅行者";
        }
        if (user.getNickname() != null && !user.getNickname().isBlank()) {
            return user.getNickname();
        }
        return user.getUsername() == null || user.getUsername().isBlank() ? "旅行者" : user.getUsername();
    }

    private String requiredText(String raw, int max, String emptyMessage) {
        String text = raw == null ? "" : raw.trim().replace("\u0000", "");
        if (text.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, emptyMessage);
        }
        if (text.length() > max) {
            throw new BizException(ErrorCode.BAD_REQUEST, "内容最多 " + max + " 个字符");
        }
        return text;
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    private boolean isDeleted(Integer flag) {
        return Integer.valueOf(1).equals(flag);
    }

    private String upper(String value) {
        return value == null ? null : value.trim().toUpperCase();
    }

    private record TargetContext(CommunityArticle article, CommunityComment comment) {
    }

    private record ReasonSpec(String label, String risk) {
    }
}
