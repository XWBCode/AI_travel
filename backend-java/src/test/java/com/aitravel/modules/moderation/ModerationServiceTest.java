package com.aitravel.modules.moderation;

import com.aitravel.common.api.ErrorCode;
import com.aitravel.common.exception.BizException;
import com.aitravel.common.web.CurrentUser;
import com.aitravel.modules.community.entity.CommunityArticle;
import com.aitravel.modules.community.entity.CommunityComment;
import com.aitravel.modules.community.mapper.CommunityArticleMapper;
import com.aitravel.modules.community.mapper.CommunityCommentMapper;
import com.aitravel.modules.moderation.dto.AppealCreateRequest;
import com.aitravel.modules.moderation.dto.AppealReviewRequest;
import com.aitravel.modules.moderation.dto.CommunityAppealVO;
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
import com.aitravel.modules.moderation.service.ModerationRecorder;
import com.aitravel.modules.notification.service.NotificationService;
import com.aitravel.modules.moderation.service.ModerationService;
import com.aitravel.modules.user.entity.User;
import com.aitravel.modules.user.mapper.UserMapper;
import com.aitravel.support.MybatisTableInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * S2-3 举报/申诉核心规则单测（纯 Mockito，不依赖数据库）：
 * 原因/风险映射、重复举报、必填说明、回避、可申诉资格与时限、维持/撤销恢复、权限拒绝。
 */
@ExtendWith(MockitoExtension.class)
class ModerationServiceTest {

    @BeforeAll
    static void initTableInfo() {
        MybatisTableInfo.init(CommunityReport.class, CommunityAppeal.class, CommunityArticle.class,
                CommunityComment.class, ModerationAction.class, User.class);
    }

    @AfterEach
    void clearPrincipal() {
        CurrentUser.unbind();
    }

    @Mock
    private CommunityReportMapper reportMapper;
    @Mock
    private ModerationActionMapper actionMapper;
    @Mock
    private CommunityAppealMapper appealMapper;
    @Mock
    private ModerationAuditLogMapper auditLogMapper;
    @Mock
    private CommunityArticleMapper articleMapper;
    @Mock
    private CommunityCommentMapper commentMapper;
    @Mock
    private UserMapper userMapper;
    @Mock
    private ModerationRecorder recorder;
    @Mock
    private NotificationService notificationService;
    @InjectMocks
    private ModerationService service;

    // ---------------- 举报创建 ----------------

    @Test
    @DisplayName("OTHER 类型没有补充说明被拒绝，且不写库")
    void createReportRejectsOtherWithoutDetail() {
        bind(1L, "USER");
        ReportCreateRequest req = reportReq("ARTICLE", 100L, "OTHER", "   ");
        BizException e = assertThrows(BizException.class, () -> service.createReport(req));
        assertEquals(ErrorCode.BAD_REQUEST, e.getErrorCode());
        verifyNoInteractions(reportMapper, articleMapper);
    }

    @Test
    @DisplayName("举报未发布文章返回 30308，不落库")
    void createReportRejectsNonPublicTarget() {
        bind(1L, "USER");
        when(articleMapper.selectRawById(100L))
                .thenReturn(article(100L, 20L, CommunityArticle.PENDING));
        ReportCreateRequest req = reportReq("ARTICLE", 100L, "ILLEGAL", "违法");
        BizException e = assertThrows(BizException.class, () -> service.createReport(req));
        assertEquals(ErrorCode.COMMUNITY_REPORT_TARGET_INVALID, e.getErrorCode());
        verify(reportMapper, never()).insert(any(CommunityReport.class));
    }

    @Test
    @DisplayName("举报成功：风险等级服务端映射、active_key 生成、详情带目标上下文")
    void createReportMapsRiskAndActiveKey() {
        bind(10L, "USER");
        CommunityArticle a = article(100L, 20L, CommunityArticle.PUBLISHED);
        when(articleMapper.selectRawById(100L)).thenReturn(a);
        when(reportMapper.insert(any(CommunityReport.class))).thenReturn(1);
        when(userMapper.selectBatchIds(any())).thenReturn(List.of(user(20L, "USER")));
        ReportVO vo = service.createReport(reportReq("ARTICLE", 100L, "ILLEGAL", "  spam  "));

        ArgumentCaptor<CommunityReport> captor = ArgumentCaptor.forClass(CommunityReport.class);
        verify(reportMapper).insert(captor.capture());
        CommunityReport saved = captor.getValue();
        assertEquals(10L, saved.getReporterId());
        assertEquals(CommunityReport.RISK_HIGH, saved.getRiskLevel());
        assertEquals("10:ARTICLE:100", saved.getActiveKey());
        assertEquals(CommunityReport.PENDING, saved.getStatus());
        assertEquals("spam", saved.getDetail());
        assertEquals("标题100", vo.getArticleTitle());
        assertEquals("摘要100", vo.getTargetPreview());
        assertEquals("用户20", vo.getTargetAuthorName());
    }

    @Test
    @DisplayName("待处理期间重复举报同对象返回 30307（唯一键兜底）")
    void createReportDuplicateMapsToDedicatedCode() {
        bind(10L, "USER");
        when(articleMapper.selectRawById(100L))
                .thenReturn(article(100L, 20L, CommunityArticle.PUBLISHED));
        when(reportMapper.insert(any(CommunityReport.class)))
                .thenThrow(new DuplicateKeyException("uk_community_report_active"));
        BizException e = assertThrows(BizException.class,
                () -> service.createReport(reportReq("ARTICLE", 100L, "FALSE_INFO", "不实")));
        assertEquals(ErrorCode.COMMUNITY_REPORT_DUPLICATE, e.getErrorCode());
    }

    // ---------------- 举报处置 ----------------

    @Test
    @DisplayName("非审核员访问举报处理台被 403 拒绝")
    void nonReviewerCannotListAdminReports() {
        bind(1L, "USER");
        BizException e = assertThrows(BizException.class,
                () -> service.adminReports(1, 20, null, null));
        assertEquals(ErrorCode.FORBIDDEN, e.getErrorCode());
        verifyNoInteractions(reportMapper);
    }

    @Test
    @DisplayName("涉及本人文章的审核员不能处理该举报（403/30313）")
    void resolveReportBlocksInvolvedArticleAuthor() {
        bind(40L, "COMMUNITY_MODERATOR");
        CommunityReport pending = report(502L, "ARTICLE", 100L, 100L, 40L, "PENDING");
        when(reportMapper.lockById(502L)).thenReturn(pending);
        when(articleMapper.selectRawById(100L))
                .thenReturn(article(100L, 40L, CommunityArticle.PUBLISHED));
        BizException e = assertThrows(BizException.class,
                () -> service.resolveReport(502L, resolveReq("DISMISS", "证据不足")));
        assertEquals(ErrorCode.MODERATION_CONFLICT_OF_INTEREST, e.getErrorCode());
        verify(reportMapper, never()).selectPendingByTarget(any(), any());
        verify(reportMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("不受理：必须填写说明，终态 DISMISSED 并写 REPORT_DISMISS 审核记录")
    void resolveDismissWritesAuditAndReleasesActiveKey() {
        bind(30L, "COMMUNITY_MODERATOR");
        CommunityReport pending = report(501L, "ARTICLE", 100L, 100L, 40L, "PENDING");
        CommunityReport done = report(501L, "ARTICLE", 100L, 100L, 40L, "DISMISSED");
        done.setDecision(CommunityReport.DECISION_DISMISS);
        done.setResolution("证据不足");
        done.setHandledBy(30L);
        done.setHandledAt(LocalDateTime.now());
        when(reportMapper.lockById(501L)).thenReturn(pending);
        when(reportMapper.selectById(501L)).thenReturn(done);
        when(articleMapper.selectRawById(100L))
                .thenReturn(article(100L, 40L, CommunityArticle.PUBLISHED));
        when(reportMapper.update(isNull(), any())).thenReturn(1);
        when(userMapper.selectBatchIds(any())).thenReturn(List.of(
                user(30L, "COMMUNITY_MODERATOR"), user(40L, "USER")));

        ReportAdminVO vo = service.resolveReport(501L, resolveReq("DISMISS", "证据不足"));
        assertEquals(CommunityReport.DISMISSED, vo.getStatus());
        assertEquals(CommunityReport.DECISION_DISMISS, vo.getDecision());
        assertNull(vo.getHandleBlockedReason());
        verify(articleMapper, never()).takedownIfPublished(any(), any(), any(), any());
        verify(recorder).audit(eq(30L), eq(ModerationAuditLog.REPORT_DISMISS), eq("REPORT"),
                eq(501L), eq(100L), eq(40L), eq("证据不足"), eq("PENDING"), eq("DISMISSED"), any());
    }

    @Test
    @DisplayName("处理评论举报：删除评论、计数-1、生成处置记录与双审核记录、举报 RESOLVED")
    void resolveRemoveCommentCreatesActionAndAudits() {
        bind(30L, "COMMUNITY_MODERATOR");
        CommunityReport pending = report(503L, "COMMENT", 200L, 100L, 40L, "PENDING");
        CommunityReport done = report(503L, "COMMENT", 200L, 100L, 40L, "RESOLVED");
        done.setDecision(CommunityReport.DECISION_REMOVE_COMMENT);
        done.setResolution("违规");
        done.setHandledBy(30L);
        done.setHandledAt(LocalDateTime.now());
        when(reportMapper.lockById(503L)).thenReturn(pending);
        when(reportMapper.selectPendingByTarget("COMMENT", 200L)).thenReturn(List.of(pending));
        when(reportMapper.selectById(503L)).thenReturn(done);
        when(commentMapper.selectRawById(200L)).thenReturn(comment(200L, 100L, 40L, "违规评论", 0));
        when(articleMapper.selectRawById(100L))
                .thenReturn(article(100L, 50L, CommunityArticle.PUBLISHED));
        when(commentMapper.softDeleteById(eq(200L), any())).thenReturn(1);
        when(reportMapper.update(isNull(), any())).thenReturn(1);
        when(userMapper.selectBatchIds(any())).thenReturn(List.of(
                user(30L, "COMMUNITY_MODERATOR"), user(40L, "USER"), user(50L, "USER")));
        ModerationAction action = new ModerationAction();
        action.setId(900L);
        when(recorder.createAction(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(action);

        ReportAdminVO vo = service.resolveReport(503L, resolveReq("REMOVE_COMMENT", "违规"));

        assertEquals(CommunityReport.RESOLVED, vo.getStatus());
        assertEquals(CommunityReport.DECISION_REMOVE_COMMENT, vo.getDecision());
        assertEquals("违规评论", vo.getTargetPreview());
        verify(commentMapper).softDeleteById(eq(200L), any());
        verify(articleMapper).changeCommentCount(100L, -1);
        verify(recorder).createAction(eq(ModerationAction.COMMENT_REMOVE), eq("COMMENT"), eq(200L),
                eq(100L), eq(40L), eq(30L), eq("REPORT"), eq(503L), eq("违规"),
                eq("PUBLISHED"), eq("REMOVED"), any(LocalDateTime.class));
        verify(recorder).audit(eq(30L), eq(ModerationAuditLog.COMMENT_REMOVE), eq("COMMENT"),
                eq(200L), eq(100L), eq(40L), eq("违规"), eq("PUBLISHED"), eq("REMOVED"),
                contains("reportId=503"));
        verify(recorder, times(2)).audit(eq(30L), any(), any(), any(), any(), any(), any(),
                any(), any(), any());
    }

    // ---------------- 申诉提交 ----------------

    @Test
    @DisplayName("被处置评论作者在期限内提交一次申诉成功，内容保持不可见")
    void createAppealSuccess() {
        bind(50L, "USER");
        ModerationAction action = action(900L, ModerationAction.COMMENT_REMOVE, "COMMENT",
                200L, 100L, 50L, 30L);
        when(actionMapper.selectById(900L)).thenReturn(action);
        when(appealMapper.selectByActionId(900L)).thenReturn(null);
        when(commentMapper.selectRawById(200L)).thenReturn(comment(200L, 100L, 50L, "被删评论", 1));
        when(articleMapper.selectRawById(100L))
                .thenReturn(article(100L, 60L, CommunityArticle.PUBLISHED));
        when(appealMapper.insert(any(CommunityAppeal.class))).thenReturn(1);
        AppealCreateRequest req = new AppealCreateRequest();
        req.setActionId(900L);
        req.setReason(" 我没有违规 ");

        CommunityAppealVO vo = service.createAppeal(req);
        assertEquals(CommunityAppeal.PENDING_REVIEW, vo.getStatus());
        assertEquals(ModerationAction.COMMENT_REMOVE, vo.getActionType());
        assertEquals("被删评论", vo.getTargetPreview());
        assertEquals("我没有违规", vo.getReason());
        ArgumentCaptor<CommunityAppeal> captor = ArgumentCaptor.forClass(CommunityAppeal.class);
        verify(appealMapper).insert(captor.capture());
        assertEquals(50L, captor.getValue().getAppellantId());
        assertEquals(900L, captor.getValue().getActionId());
        verify(commentMapper, never()).restoreRemovedById(any(), any());
    }

    @Test
    @DisplayName("非被处置内容作者本人不能申诉（403）")
    void createAppealRejectsNonOwner() {
        bind(60L, "USER");
        ModerationAction action = action(900L, ModerationAction.COMMENT_REMOVE, "COMMENT",
                200L, 100L, 50L, 30L);
        when(actionMapper.selectById(900L)).thenReturn(action);
        AppealCreateRequest req = new AppealCreateRequest();
        req.setActionId(900L);
        req.setReason("代他人申诉");
        BizException e = assertThrows(BizException.class, () -> service.createAppeal(req));
        assertEquals(ErrorCode.FORBIDDEN, e.getErrorCode());
        verify(appealMapper, never()).insert(any(CommunityAppeal.class));
    }

    @Test
    @DisplayName("超过 7 天申诉期限被拒绝（30311）")
    void createAppealRejectsExpiredDeadline() {
        bind(50L, "USER");
        ModerationAction action = action(900L, ModerationAction.COMMENT_REMOVE, "COMMENT",
                200L, 100L, 50L, 30L);
        action.setAppealDeadline(LocalDateTime.now().minusMinutes(1));
        when(actionMapper.selectById(900L)).thenReturn(action);
        AppealCreateRequest req = new AppealCreateRequest();
        req.setActionId(900L);
        req.setReason("迟到的申诉");
        BizException e = assertThrows(BizException.class, () -> service.createAppeal(req));
        assertEquals(ErrorCode.COMMUNITY_APPEAL_DEADLINE_EXPIRED, e.getErrorCode());
        verify(appealMapper, never()).insert(any(CommunityAppeal.class));
    }

    @Test
    @DisplayName("同一处置重复申诉被拒绝（30312）")
    void createAppealRejectsDuplicate() {
        bind(50L, "USER");
        ModerationAction action = action(900L, ModerationAction.COMMENT_REMOVE, "COMMENT",
                200L, 100L, 50L, 30L);
        when(actionMapper.selectById(900L)).thenReturn(action);
        when(appealMapper.selectByActionId(900L)).thenReturn(new CommunityAppeal());
        AppealCreateRequest req = new AppealCreateRequest();
        req.setActionId(900L);
        req.setReason("再次申诉");
        BizException e = assertThrows(BizException.class, () -> service.createAppeal(req));
        assertEquals(ErrorCode.COMMUNITY_APPEAL_ALREADY_EXISTS, e.getErrorCode());
        verify(appealMapper, never()).insert(any(CommunityAppeal.class));
    }

    // ---------------- 申诉复核 ----------------

    @Test
    @DisplayName("原处置人不能复核该申诉（403/30313）")
    void reviewAppealBlocksOriginalActor() {
        bind(30L, "COMMUNITY_MODERATOR");
        CommunityAppeal appeal = appeal(700L, 900L, "ARTICLE", 100L, 100L, 40L);
        ModerationAction action = action(900L, ModerationAction.ARTICLE_TAKEDOWN, "ARTICLE",
                100L, 100L, 40L, 30L);
        when(appealMapper.lockById(700L)).thenReturn(appeal);
        when(actionMapper.selectById(900L)).thenReturn(action);
        when(articleMapper.selectRawById(100L))
                .thenReturn(article(100L, 40L, CommunityArticle.ARCHIVED));
        BizException e = assertThrows(BizException.class,
                () -> service.reviewAppeal(700L, reviewReq("OVERTURN", "撤销")));
        assertEquals(ErrorCode.MODERATION_CONFLICT_OF_INTEREST, e.getErrorCode());
        verify(appealMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("复核维持：内容不复原，申诉 UPHELD，写 APPEAL_REVIEW")
    void reviewAppealUpholdKeepsContentRemoved() {
        bind(60L, "COMMUNITY_MODERATOR");
        CommunityAppeal appeal = appeal(700L, 900L, "ARTICLE", 100L, 100L, 40L);
        CommunityAppeal upheld = appeal(700L, 900L, "ARTICLE", 100L, 100L, 40L);
        upheld.setStatus(CommunityAppeal.UPHELD);
        upheld.setReviewerId(60L);
        upheld.setReviewNote("维持下架");
        upheld.setReviewedAt(LocalDateTime.now());
        ModerationAction action = action(900L, ModerationAction.ARTICLE_TAKEDOWN, "ARTICLE",
                100L, 100L, 40L, 30L);
        when(appealMapper.lockById(700L)).thenReturn(appeal);
        when(actionMapper.selectById(900L)).thenReturn(action);
        when(articleMapper.selectRawById(100L))
                .thenReturn(article(100L, 40L, CommunityArticle.ARCHIVED));
        when(appealMapper.update(isNull(), any())).thenReturn(1);
        when(appealMapper.selectById(700L)).thenReturn(upheld);
        when(userMapper.selectBatchIds(any())).thenReturn(List.of(
                user(60L, "COMMUNITY_MODERATOR"), user(40L, "USER"), user(30L, "ADMIN")));

        assertEquals(CommunityAppeal.UPHELD,
                service.reviewAppeal(700L, reviewReq("UPHOLD", "维持下架")).getStatus());
        verify(articleMapper, never()).restoreArchivedToPublished(any(), any());
        verify(recorder).audit(eq(60L), eq(ModerationAuditLog.APPEAL_REVIEW), eq("APPEAL"),
                eq(700L), eq(100L), eq(40L), eq("维持下架"), eq("PENDING_REVIEW"), eq("UPHELD"), any());
    }

    @Test
    @DisplayName("复核撤销文章下架：恢复 PUBLISHED，写 ARTICLE_RESTORE 与 APPEAL_REVIEW")
    void reviewAppealOverturnRestoresArticle() {
        bind(60L, "COMMUNITY_MODERATOR");
        CommunityAppeal appeal = appeal(700L, 900L, "ARTICLE", 100L, 100L, 40L);
        CommunityAppeal overturned = appeal(700L, 900L, "ARTICLE", 100L, 100L, 40L);
        overturned.setStatus(CommunityAppeal.OVERTURNED);
        overturned.setReviewerId(60L);
        overturned.setReviewNote("误判，恢复");
        overturned.setReviewedAt(LocalDateTime.now());
        ModerationAction action = action(900L, ModerationAction.ARTICLE_TAKEDOWN, "ARTICLE",
                100L, 100L, 40L, 30L);
        when(appealMapper.lockById(700L)).thenReturn(appeal);
        when(actionMapper.selectById(900L)).thenReturn(action);
        when(articleMapper.selectRawById(100L))
                .thenReturn(article(100L, 40L, CommunityArticle.ARCHIVED));
        when(articleMapper.restoreArchivedToPublished(eq(100L), any())).thenReturn(1);
        when(appealMapper.update(isNull(), any())).thenReturn(1);
        when(appealMapper.selectById(700L)).thenReturn(overturned);
        when(userMapper.selectBatchIds(any())).thenReturn(List.of(
                user(60L, "COMMUNITY_MODERATOR"), user(40L, "USER"), user(30L, "ADMIN")));

        assertEquals(CommunityAppeal.OVERTURNED,
                service.reviewAppeal(700L, reviewReq("OVERTURN", "误判，恢复")).getStatus());
        verify(articleMapper).restoreArchivedToPublished(eq(100L), any());
        verify(recorder).audit(eq(60L), eq(ModerationAuditLog.ARTICLE_RESTORE), eq("ARTICLE"),
                eq(100L), eq(100L), eq(40L), eq("误判，恢复"), eq("ARCHIVED"), eq("PUBLISHED"),
                contains("appealId=700"));
        verify(recorder).audit(eq(60L), eq(ModerationAuditLog.APPEAL_REVIEW), eq("APPEAL"),
                eq(700L), eq(100L), eq(40L), eq("误判，恢复"), eq("PENDING_REVIEW"),
                eq("OVERTURNED"), contains("actionId=900"));
    }

    @Test
    @DisplayName("内容状态不可恢复时撤销失败，不改申诉状态（409/30314）")
    void reviewAppealOverturnRejectsNonRestorableTarget() {
        bind(60L, "COMMUNITY_MODERATOR");
        CommunityAppeal appeal = appeal(700L, 900L, "ARTICLE", 100L, 100L, 40L);
        ModerationAction action = action(900L, ModerationAction.ARTICLE_TAKEDOWN, "ARTICLE",
                100L, 100L, 40L, 30L);
        when(appealMapper.lockById(700L)).thenReturn(appeal);
        when(actionMapper.selectById(900L)).thenReturn(action);
        when(articleMapper.selectRawById(100L))
                .thenReturn(article(100L, 40L, CommunityArticle.PUBLISHED));
        when(articleMapper.restoreArchivedToPublished(eq(100L), any())).thenReturn(0);
        BizException e = assertThrows(BizException.class,
                () -> service.reviewAppeal(700L, reviewReq("OVERTURN", "撤销")));
        assertEquals(ErrorCode.MODERATION_TARGET_STATE_INVALID, e.getErrorCode());
        verify(appealMapper, never()).update(any(), any());
    }

    // ---------------- 测试数据构造 ----------------

    private void bind(long userId, String role) {
        CurrentUser.bind(null, user(userId, role));
    }

    private User user(long id, String role) {
        User u = new User();
        u.setId(id);
        u.setUsername("u" + id);
        u.setNickname("用户" + id);
        u.setRole(role);
        u.setStatus(0);
        return u;
    }

    private CommunityArticle article(long id, long authorId, String status) {
        CommunityArticle a = new CommunityArticle();
        a.setId(id);
        a.setUserId(authorId);
        a.setStatus(status);
        a.setDeleted(0);
        a.setTitle("标题" + id);
        a.setSummary("摘要" + id);
        a.setContent("正文" + id);
        a.setCategory("其他");
        return a;
    }

    private CommunityComment comment(long id, long articleId, long userId, String content, int deleted) {
        CommunityComment c = new CommunityComment();
        c.setId(id);
        c.setArticleId(articleId);
        c.setUserId(userId);
        c.setContent(content);
        c.setDeleted(deleted);
        return c;
    }

    private CommunityReport report(long id, String targetType, long targetId, long articleId,
                                   long targetUserId, String status) {
        CommunityReport r = new CommunityReport();
        r.setId(id);
        r.setReporterId(999L);
        r.setTargetType(targetType);
        r.setTargetId(targetId);
        r.setArticleId(articleId);
        r.setTargetUserId(targetUserId);
        r.setReasonCode(CommunityReport.REASON_PRIVACY);
        r.setDetail("说明");
        r.setRiskLevel(CommunityReport.RISK_HIGH);
        r.setStatus(status);
        r.setCreateTime(LocalDateTime.now().minusMinutes(5));
        r.setUpdateTime(LocalDateTime.now().minusMinutes(5));
        return r;
    }

    private ModerationAction action(long id, String actionType, String targetType, long targetId,
                                    long articleId, long targetUserId, long actorId) {
        ModerationAction a = new ModerationAction();
        a.setId(id);
        a.setActionType(actionType);
        a.setTargetType(targetType);
        a.setTargetId(targetId);
        a.setArticleId(articleId);
        a.setTargetUserId(targetUserId);
        a.setActorId(actorId);
        a.setOrigin(ModerationAction.ORIGIN_DIRECT);
        a.setAppealable(1);
        a.setAppealDeadline(LocalDateTime.now().plusDays(7));
        a.setCreateTime(LocalDateTime.now().minusHours(1));
        return a;
    }

    private CommunityAppeal appeal(long id, long actionId, String targetType, long targetId,
                                   long articleId, long appellantId) {
        CommunityAppeal a = new CommunityAppeal();
        a.setId(id);
        a.setActionId(actionId);
        a.setTargetType(targetType);
        a.setTargetId(targetId);
        a.setArticleId(articleId);
        a.setAppellantId(appellantId);
        a.setReason("申诉说明");
        a.setStatus(CommunityAppeal.PENDING_REVIEW);
        a.setCreateTime(LocalDateTime.now().minusHours(1));
        a.setUpdateTime(LocalDateTime.now().minusHours(1));
        return a;
    }

    private ReportCreateRequest reportReq(String targetType, Long targetId, String reasonCode, String detail) {
        ReportCreateRequest req = new ReportCreateRequest();
        req.setTargetType(targetType);
        req.setTargetId(targetId);
        req.setReasonCode(reasonCode);
        req.setDetail(detail);
        return req;
    }

    private ResolveReportRequest resolveReq(String decision, String note) {
        ResolveReportRequest req = new ResolveReportRequest();
        req.setDecision(decision);
        req.setNote(note);
        return req;
    }

    private AppealReviewRequest reviewReq(String decision, String note) {
        AppealReviewRequest req = new AppealReviewRequest();
        req.setDecision(decision);
        req.setNote(note);
        return req;
    }
}
