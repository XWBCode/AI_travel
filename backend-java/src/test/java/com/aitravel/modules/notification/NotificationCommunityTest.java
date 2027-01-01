package com.aitravel.modules.notification;

import com.aitravel.modules.notification.entity.Notification;
import com.aitravel.modules.notification.mapper.NotificationMapper;
import com.aitravel.modules.notification.service.NotificationService;
import com.aitravel.modules.plan.entity.TravelPlan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** S2-5 社区通知文案/链接/收件人/严格同事务单测（不依赖数据库）。 */
class NotificationCommunityTest {

    @Test
    @DisplayName("文章四类通知：收件人/类型/标题/正文/深链/refId 正确")
    void articleEvents() {
        Notification published = capture(s -> s.communityArticlePublished(20L, 100L, "成都攻略"));
        assertEquals(20L, published.getUserId());
        assertNull(published.getPlanId());
        assertEquals(Notification.COMMUNITY_ARTICLE_PUBLISHED, published.getType());
        assertEquals("游记已发布", published.getTitle());
        assertEquals("《成都攻略》已通过审核并公开展示。", published.getBody());
        assertEquals("/community/articles/100", published.getLink());
        assertEquals(100L, published.getRefId());
        assertNull(published.getReadAt());

        Notification rejected = capture(s -> s.communityArticleRejected(20L, 100L, "成都攻略", "缺少实用信息"));
        assertEquals(Notification.COMMUNITY_ARTICLE_REJECTED, rejected.getType());
        assertTrue(rejected.getBody().contains("缺少实用信息"));
        assertTrue(rejected.getBody().contains("重新提交"));
        assertEquals("/community/editor/100", rejected.getLink());

        Notification takedown = capture(s -> s.communityArticleTakedown(20L, 100L, "成都攻略", "内容违规"));
        assertEquals(Notification.COMMUNITY_ARTICLE_TAKEDOWN, takedown.getType());
        assertTrue(takedown.getBody().contains("内容违规"));
        assertTrue(takedown.getBody().contains("7 天内"));
        assertEquals("/community/articles/100", takedown.getLink());

        Notification restored = capture(s -> s.communityArticleRestored(20L, 100L, "成都攻略"));
        assertEquals(Notification.COMMUNITY_ARTICLE_RESTORED, restored.getType());
        assertTrue(restored.getBody().contains("恢复公开展示"));
        assertEquals("/community/articles/100", restored.getLink());
    }

    @Test
    @DisplayName("评论四类通知：通过/驳回/移除/恢复的接收人、正文与链接")
    void commentEvents() {
        Notification approved = capture(s -> s.communityCommentApproved(30L, 200L, 100L, "成都攻略"));
        assertEquals(30L, approved.getUserId());
        assertEquals(Notification.COMMUNITY_COMMENT_APPROVED, approved.getType());
        assertEquals("评论已通过复核", approved.getTitle());
        assertTrue(approved.getBody().contains("《成都攻略》"));
        assertEquals("/community/articles/100", approved.getLink());
        assertEquals(200L, approved.getRefId());

        Notification rejected = capture(s -> s.communityCommentRejected(30L, 200L, 100L, "成都攻略", "广告导流"));
        assertEquals(Notification.COMMUNITY_COMMENT_REJECTED, rejected.getType());
        assertTrue(rejected.getBody().contains("广告导流"));
        assertTrue(rejected.getBody().contains("7 天内"));
        assertEquals("/community/reports", rejected.getLink());

        Notification removed = capture(s -> s.communityCommentRemoved(30L, 200L, 100L, "成都攻略", null));
        assertEquals(Notification.COMMUNITY_COMMENT_REMOVED, removed.getType());
        assertEquals("你在《成都攻略》下的评论已被移除。如有异议，可在 7 天内到「举报与申诉」提交申诉。",
                removed.getBody());
        assertEquals("/community/reports", removed.getLink());

        Notification restored = capture(s -> s.communityCommentRestored(30L, 200L, 100L, "成都攻略"));
        assertEquals(Notification.COMMUNITY_COMMENT_RESTORED, restored.getType());
        assertTrue(restored.getBody().contains("恢复公开展示"));
        assertEquals("/community/articles/100", restored.getLink());
    }

    @Test
    @DisplayName("举报处理结果：三种结论文案、说明与 /community/reports 链接")
    void reportResult() {
        Notification dismissed = capture(s -> s.communityReportResult(40L, 300L, "DISMISS", "证据不足"));
        assertEquals(40L, dismissed.getUserId());
        assertEquals(Notification.COMMUNITY_REPORT_RESULT, dismissed.getType());
        assertEquals("举报处理结果", dismissed.getTitle());
        assertEquals("你提交的举报已处理：不予受理。处理说明：证据不足", dismissed.getBody());
        assertEquals("/community/reports", dismissed.getLink());
        assertEquals(300L, dismissed.getRefId());

        Notification removed = capture(s -> s.communityReportResult(40L, 301L, "REMOVE_COMMENT", "已删除违规评论"));
        assertTrue(removed.getBody().contains("已删除评论"));
        assertTrue(removed.getBody().contains("已删除违规评论"));

        Notification takedown = capture(s -> s.communityReportResult(40L, 302L, "TAKEDOWN_ARTICLE", ""));
        assertEquals("你提交的举报已处理：已下架文章。", takedown.getBody());
    }

    @Test
    @DisplayName("申诉结果：维持回举报页；撤销回到文章页；正文含复核说明")
    void appealResult() {
        Notification upheld = capture(s -> s.communityAppealResult(50L, 400L, "成都攻略", 100L, false, "维持下架"));
        assertEquals(50L, upheld.getUserId());
        assertEquals(Notification.COMMUNITY_APPEAL_RESULT, upheld.getType());
        assertEquals("申诉复核结果", upheld.getTitle());
        assertTrue(upheld.getBody().contains("维持原处置"));
        assertTrue(upheld.getBody().contains("维持下架"));
        assertEquals("/community/reports", upheld.getLink());
        assertEquals(400L, upheld.getRefId());

        Notification overturned = capture(s -> s.communityAppealResult(50L, 401L, "成都攻略", 100L, true, "误判"));
        assertTrue(overturned.getBody().contains("撤销并恢复展示"));
        assertEquals("/community/articles/100", overturned.getLink());
    }

    @Test
    @DisplayName("空标题兜底《未命名游记》；超长标题/正文截断到 120/300")
    void blankTitleFallbackAndTruncation() {
        Notification blank = capture(s -> s.communityArticlePublished(20L, 100L, "   "));
        assertTrue(blank.getBody().startsWith("《未命名游记》"));

        String longTitle = "标".repeat(150);
        String longReason = "因".repeat(400);
        Notification truncated = capture(s -> s.communityArticleRejected(20L, 100L, longTitle, longReason));
        assertTrue(truncated.getTitle().length() <= 120);
        assertTrue(truncated.getBody().length() <= 300);
        assertEquals("游记未通过审核", truncated.getTitle());
        assertTrue(truncated.getBody().endsWith("…"));
    }

    @Test
    @DisplayName("社区通知写失败抛出（业务回滚）；计划通知失败仍被吞掉")
    void strictFailureVsPlanTolerance() {
        NotificationMapper mapper = mock(NotificationMapper.class);
        when(mapper.insert(any(Notification.class))).thenThrow(new RuntimeException("db down"));
        NotificationService service = new NotificationService(mapper);

        assertThrows(RuntimeException.class, () -> service.communityArticlePublished(20L, 100L, "标题"));
        assertThrows(RuntimeException.class, () -> service.communityCommentApproved(30L, 200L, 100L, "标题"));

        TravelPlan plan = new TravelPlan();
        plan.setId(1L);
        plan.setUserId(2L);
        plan.setTitle("成都三日");
        assertDoesNotThrow(() -> service.planEvent(plan, Notification.PLAN_CONFIRMED));
    }

    private Notification capture(Consumer<NotificationService> action) {
        NotificationMapper mapper = mock(NotificationMapper.class);
        when(mapper.insert(any(Notification.class))).thenReturn(1);
        NotificationService service = new NotificationService(mapper);
        action.accept(service);
        ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
        verify(mapper).insert(captor.capture());
        return captor.getValue();
    }
}
