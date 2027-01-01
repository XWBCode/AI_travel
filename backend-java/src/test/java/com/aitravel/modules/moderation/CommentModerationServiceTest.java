package com.aitravel.modules.moderation;

import com.aitravel.common.api.ErrorCode;
import com.aitravel.common.exception.BizException;
import com.aitravel.common.web.CurrentUser;
import com.aitravel.modules.community.entity.CommunityArticle;
import com.aitravel.modules.community.entity.CommunityComment;
import com.aitravel.modules.community.mapper.CommunityArticleMapper;
import com.aitravel.modules.community.mapper.CommunityCommentMapper;
import com.aitravel.modules.moderation.dto.CommentReviewRequest;
import com.aitravel.modules.moderation.dto.PendingCommentVO;
import com.aitravel.modules.moderation.entity.ModerationAction;
import com.aitravel.modules.moderation.entity.ModerationAuditLog;
import com.aitravel.modules.moderation.entity.ModerationScan;
import com.aitravel.modules.moderation.service.CommentModerationService;
import com.aitravel.modules.moderation.service.ContentScreeningService;
import com.aitravel.modules.moderation.service.ModerationRecorder;
import com.aitravel.modules.notification.service.NotificationService;
import com.aitravel.modules.user.entity.User;
import com.aitravel.modules.user.mapper.UserMapper;
import com.aitravel.support.MybatisTableInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** S2-4 待审评论人工复核单测：回避、通过/驳回、计数、处置记录与并发冲突。 */
@ExtendWith(MockitoExtension.class)
class CommentModerationServiceTest {

    @BeforeAll
    static void initTableInfo() {
        MybatisTableInfo.init(CommunityComment.class, CommunityArticle.class, ModerationAction.class, User.class);
    }

    @AfterEach
    void clearPrincipal() {
        CurrentUser.unbind();
    }

    @Mock
    private CommunityCommentMapper commentMapper;
    @Mock
    private CommunityArticleMapper articleMapper;
    @Mock
    private UserMapper userMapper;
    @Mock
    private ContentScreeningService screeningService;
    @Mock
    private ModerationRecorder recorder;
    @Mock
    private NotificationService notificationService;
    @InjectMocks
    private CommentModerationService service;

    @Test
    @DisplayName("非审核员访问待审评论队列被 403")
    void nonReviewerCannotListPending() {
        bind(1L, "USER");
        BizException e = assertThrows(BizException.class, () -> service.pendingComments(1, 20));
        assertEquals(ErrorCode.FORBIDDEN, e.getErrorCode());
        verifyNoInteractions(commentMapper);
    }

    @Test
    @DisplayName("评论作者兼审核员不能复核自己的评论（403/30313）")
    void blocksCommentAuthor() {
        bind(30L, "COMMUNITY_MODERATOR");
        when(commentMapper.selectRawById(100L)).thenReturn(comment(30L, "PENDING", 0));
        when(articleMapper.selectById(10L)).thenReturn(article(40L, CommunityArticle.PUBLISHED));
        BizException e = assertThrows(BizException.class,
                () -> service.reviewComment(100L, req("APPROVE", null)));
        assertEquals(ErrorCode.MODERATION_CONFLICT_OF_INTEREST, e.getErrorCode());
        verify(commentMapper, never()).approvePendingById(any(), any(), any());
        verify(commentMapper, never()).rejectPendingById(any(), any(), any(), any());
    }

    @Test
    @DisplayName("文章作者兼审核员不能复核自己文章下的待审评论（403/30313）")
    void blocksArticleAuthor() {
        bind(40L, "COMMUNITY_MODERATOR");
        when(commentMapper.selectRawById(100L)).thenReturn(comment(30L, "PENDING", 0));
        when(articleMapper.selectById(10L)).thenReturn(article(40L, CommunityArticle.PUBLISHED));
        BizException e = assertThrows(BizException.class,
                () -> service.reviewComment(100L, req("REJECT", "不该成功")));
        assertEquals(ErrorCode.MODERATION_CONFLICT_OF_INTEREST, e.getErrorCode());
        verify(commentMapper, never()).rejectPendingById(any(), any(), any(), any());
    }

    @Test
    @DisplayName("驳回必须填写原因（未填不读库）")
    void rejectRequiresNote() {
        bind(50L, "COMMUNITY_MODERATOR");
        BizException e = assertThrows(BizException.class,
                () -> service.reviewComment(100L, req("REJECT", "   ")));
        assertEquals(ErrorCode.BAD_REQUEST, e.getErrorCode());
        verifyNoInteractions(commentMapper, articleMapper);
    }

    @Test
    @DisplayName("非法决策返回 10001")
    void invalidDecision() {
        bind(50L, "COMMUNITY_MODERATOR");
        BizException e = assertThrows(BizException.class,
                () -> service.reviewComment(100L, req("DELETE", null)));
        assertEquals(ErrorCode.BAD_REQUEST, e.getErrorCode());
        verifyNoInteractions(commentMapper);
    }

    @Test
    @DisplayName("人工通过：发布评论、计数+1、写 COMMENT_APPROVE 审核记录，不生成处置记录")
    void approvePublishesAndAudits() {
        bind(50L, "COMMUNITY_MODERATOR");
        CommunityComment pending = comment(30L, "PENDING", 0);
        CommunityComment published = comment(30L, "PUBLISHED", 0);
        when(commentMapper.selectRawById(100L)).thenReturn(pending, published);
        when(articleMapper.selectById(10L)).thenReturn(article(40L, CommunityArticle.PUBLISHED));
        when(commentMapper.approvePendingById(eq(100L), eq(50L), any())).thenReturn(1);
        when(screeningService.latest(ContentScreeningService.TARGET_COMMENT, 100L)).thenReturn(scan());
        when(screeningService.toHitVOs(any())).thenReturn(List.of());
        when(userMapper.selectBatchIds(any())).thenReturn(List.of(user(30L)));

        PendingCommentVO vo = service.reviewComment(100L, req("APPROVE", "内容正常"));

        assertEquals("PUBLISHED", vo.getStatus());
        assertFalse(vo.getCanReview());
        verify(articleMapper).changeCommentCount(10L, 1);
        verify(commentMapper, never()).rejectPendingById(any(), any(), any(), any());
        verify(recorder, never()).createAction(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
        verify(recorder).audit(eq(50L), eq(ModerationAuditLog.COMMENT_APPROVE), eq("COMMENT"),
                eq(100L), eq(10L), eq(30L), eq("内容正常"), eq("PENDING"), eq("PUBLISHED"),
                contains("rulesetVersion=v1"));
    }

    @Test
    @DisplayName("人工驳回：隐藏评论、计数不变、生成 SCAN 处置记录与 COMMENT_REMOVE 审核记录")
    void rejectHidesAndCreatesAction() {
        bind(50L, "COMMUNITY_MODERATOR");
        CommunityComment pending = comment(30L, "PENDING", 0);
        CommunityComment rejected = comment(30L, "REJECTED", 1);
        rejected.setRejectReason("广告导流");
        when(commentMapper.selectRawById(100L)).thenReturn(pending, rejected);
        when(articleMapper.selectById(10L)).thenReturn(article(40L, CommunityArticle.PUBLISHED));
        when(commentMapper.rejectPendingById(eq(100L), eq(50L), eq("广告导流"), any())).thenReturn(1);
        when(screeningService.latest(ContentScreeningService.TARGET_COMMENT, 100L)).thenReturn(scan());
        when(screeningService.toHitVOs(any())).thenReturn(List.of());
        when(userMapper.selectBatchIds(any())).thenReturn(List.of(user(30L)));
        ModerationAction action = new ModerationAction();
        action.setId(900L);
        when(recorder.createAction(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(action);

        PendingCommentVO vo = service.reviewComment(100L, req("REJECT", " 广告导流 "));

        assertEquals("REJECTED", vo.getStatus());
        assertEquals("广告导流", vo.getRejectReason());
        verify(articleMapper, never()).changeCommentCount(any(), anyInt());
        verify(recorder).createAction(eq(ModerationAction.COMMENT_REMOVE), eq("COMMENT"), eq(100L),
                eq(10L), eq(30L), eq(50L), eq("SCAN"), isNull(), eq("广告导流"),
                eq("PENDING"), eq("REMOVED"), any(LocalDateTime.class));
        verify(recorder).audit(eq(50L), eq(ModerationAuditLog.COMMENT_REMOVE), eq("COMMENT"),
                eq(100L), eq(10L), eq(30L), eq("广告导流"), eq("PENDING"), eq("REMOVED"),
                contains("actionId=900"));
    }

    @Test
    @DisplayName("并发/重复复核失败（条件更新 0 行）返回 409/30314，不写计数与审计")
    void reviewLosesRace() {
        bind(50L, "COMMUNITY_MODERATOR");
        when(commentMapper.selectRawById(100L)).thenReturn(comment(30L, "PENDING", 0));
        when(articleMapper.selectById(10L)).thenReturn(article(40L, CommunityArticle.PUBLISHED));
        when(commentMapper.approvePendingById(eq(100L), eq(50L), any())).thenReturn(0);
        when(screeningService.latest(ContentScreeningService.TARGET_COMMENT, 100L)).thenReturn(scan());
        BizException e = assertThrows(BizException.class,
                () -> service.reviewComment(100L, req("APPROVE", null)));
        assertEquals(ErrorCode.MODERATION_TARGET_STATE_INVALID, e.getErrorCode());
        verify(articleMapper, never()).changeCommentCount(any(), anyInt());
        verify(recorder, never()).audit(any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("非 PENDING 评论复核返回 30314")
    void nonPendingCommentReviewRejected() {
        bind(50L, "COMMUNITY_MODERATOR");
        when(commentMapper.selectRawById(100L)).thenReturn(comment(30L, "REJECTED", 1));
        BizException e = assertThrows(BizException.class,
                () -> service.reviewComment(100L, req("APPROVE", null)));
        assertEquals(ErrorCode.MODERATION_TARGET_STATE_INVALID, e.getErrorCode());
        verifyNoInteractions(articleMapper, recorder);
    }

    private void bind(long userId, String role) {
        CurrentUser.bind(null, user(userId, role));
    }

    private User user(long id) {
        return user(id, "USER");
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

    private CommunityArticle article(long authorId, String status) {
        CommunityArticle a = new CommunityArticle();
        a.setId(10L);
        a.setUserId(authorId);
        a.setStatus(status);
        a.setDeleted(0);
        a.setTitle("测试文章");
        return a;
    }

    private CommunityComment comment(long userId, String status, int deleted) {
        CommunityComment c = new CommunityComment();
        c.setId(100L);
        c.setArticleId(10L);
        c.setUserId(userId);
        c.setContent("测试评论内容");
        c.setStatus(status);
        c.setDeleted(deleted);
        c.setCreateTime(LocalDateTime.now().minusMinutes(5));
        return c;
    }

    private ModerationScan scan() {
        ModerationScan scan = new ModerationScan();
        scan.setId(700L);
        scan.setRulesetVersion("v1");
        scan.setRiskLevel("HIGH");
        scan.setHitCount(0);
        scan.setHitsJson("[]");
        return scan;
    }

    private CommentReviewRequest req(String decision, String note) {
        CommentReviewRequest req = new CommentReviewRequest();
        req.setDecision(decision);
        req.setNote(note);
        return req;
    }
}
