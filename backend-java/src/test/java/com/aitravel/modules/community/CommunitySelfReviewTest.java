package com.aitravel.modules.community;

import com.aitravel.common.api.ErrorCode;
import com.aitravel.common.exception.BizException;
import com.aitravel.modules.community.dto.ArticleDetailVO;
import com.aitravel.modules.community.entity.CommunityArticle;
import com.aitravel.modules.community.mapper.CommunityArticleMapper;
import com.aitravel.modules.community.mapper.CommunityCommentMapper;
import com.aitravel.modules.community.mapper.CommunityFavoriteMapper;
import com.aitravel.modules.community.mapper.CommunityLikeMapper;
import com.aitravel.modules.community.service.CommunityService;
import com.aitravel.modules.moderation.service.ContentScreeningService;
import com.aitravel.modules.notification.service.NotificationService;
import com.aitravel.modules.moderation.service.ModerationRecorder;
import com.aitravel.modules.plan.service.PlanService;
import com.aitravel.modules.user.entity.User;
import com.aitravel.modules.user.mapper.UserMapper;
import com.aitravel.support.MybatisTableInfo;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * S2 子任务 1：自审隔离（后端强制，不依赖前端隐藏）。
 *
 * <p>覆盖 PM 要求的三类主体：普通管理员（非作者）、作者兼管理员、其他管理员；
 * 同时验证作者兼管理员在详情页 canModerate=false（显示但不可操作）。
 */
@ExtendWith(MockitoExtension.class)
class CommunitySelfReviewTest {

    private static final long ARTICLE_ID = 1000L;
    private static final long AUTHOR_ADMIN = 700L;
    private static final long OTHER_ADMIN = 800L;
    private static final long AUTHOR_NORMAL = 900L;

    @BeforeAll
    static void initTableInfo() {
        // 纯 Mockito 不启动 Spring 上下文，需显式初始化 Lambda 条件构造器元数据（同 IdempotencyServiceTest）
        MybatisTableInfo.init(CommunityArticle.class);
    }

    @Mock
    private CommunityArticleMapper articleMapper;
    @Mock
    private CommunityCommentMapper commentMapper;
    @Mock
    private CommunityLikeMapper likeMapper;
    @Mock
    private CommunityFavoriteMapper favoriteMapper;
    @Mock
    private UserMapper userMapper;
    @Mock
    private PlanService planService;
    @Mock
    private ModerationRecorder moderationRecorder;
    @Mock
    private ContentScreeningService contentScreeningService;
    @Mock
    private NotificationService notificationService;
    @InjectMocks
    private CommunityService service;

    @Test
    @DisplayName("作者兼管理员：不能通过自己的待审文章，状态不更新")
    void authorAdminCannotApproveOwnPendingArticle() {
        stubArticle(AUTHOR_ADMIN, CommunityArticle.PENDING);
        stubAdmin(AUTHOR_ADMIN);

        BizException e = assertThrows(BizException.class, () -> service.approve(AUTHOR_ADMIN, ARTICLE_ID));

        assertEquals(ErrorCode.FORBIDDEN, e.getErrorCode());
        verify(articleMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("作者兼管理员：不能驳回自己的待审文章")
    void authorAdminCannotRejectOwnPendingArticle() {
        stubArticle(AUTHOR_ADMIN, CommunityArticle.PENDING);
        stubAdmin(AUTHOR_ADMIN);

        BizException e = assertThrows(BizException.class,
                () -> service.reject(AUTHOR_ADMIN, ARTICLE_ID, "请修改"));

        assertEquals(ErrorCode.FORBIDDEN, e.getErrorCode());
        verify(articleMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("作者兼管理员：不能下架自己的已发布文章")
    void authorAdminCannotTakedownOwnPublishedArticle() {
        stubArticle(AUTHOR_ADMIN, CommunityArticle.PUBLISHED);
        stubAdmin(AUTHOR_ADMIN);

        BizException e = assertThrows(BizException.class,
                () -> service.takedown(AUTHOR_ADMIN, ARTICLE_ID, "本人下架"));

        assertEquals(ErrorCode.FORBIDDEN, e.getErrorCode());
        verify(articleMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("普通管理员（非作者）可以通过他人文章")
    void ordinaryAdminCanApproveOthersArticle() {
        stubArticle(AUTHOR_NORMAL, CommunityArticle.PENDING);
        stubAdmin(OTHER_ADMIN);
        when(articleMapper.update(isNull(), any())).thenReturn(1);

        service.approve(OTHER_ADMIN, ARTICLE_ID);

        verify(articleMapper).update(isNull(), any());
    }

    @Test
    @DisplayName("同稿：作者兼管理员不能通过自己的稿，另一管理员可以通过")
    void otherAdminCanApproveAfterAuthorAdminBlocked() {
        stubArticle(AUTHOR_ADMIN, CommunityArticle.PENDING);
        stubAdmin(AUTHOR_ADMIN);
        stubAdmin(OTHER_ADMIN);

        assertThrows(BizException.class, () -> service.approve(AUTHOR_ADMIN, ARTICLE_ID));
        verify(articleMapper, never()).update(any(), any());
        when(articleMapper.update(isNull(), any())).thenReturn(1);

        service.approve(OTHER_ADMIN, ARTICLE_ID);
        verify(articleMapper).update(isNull(), any());
    }

    @Test
    @DisplayName("详情页 canModerate：作者兼管理员为 false，其他管理员为 true")
    void detailCanModerateRespectsOwnership() {
        when(articleMapper.selectById(ARTICLE_ID))
                .thenReturn(article(AUTHOR_ADMIN, CommunityArticle.PENDING));
        stubAdmin(AUTHOR_ADMIN);
        stubAdmin(OTHER_ADMIN);
        when(likeMapper.selectCount(any())).thenReturn(0L);
        when(favoriteMapper.selectCount(any())).thenReturn(0L);

        ArticleDetailVO ownView = service.detail(ARTICLE_ID, AUTHOR_ADMIN);
        assertFalse(ownView.isCanModerate(), "作者兼管理员不能看到可用的审核操作");
        assertFalse(ownView.isCanEdit(), "PENDING 不是可编辑状态");
        assertTrue(ownView.isCanDelete(), "作者仍可删除自己的文章");

        ArticleDetailVO otherView = service.detail(ARTICLE_ID, OTHER_ADMIN);
        assertTrue(otherView.isCanModerate(), "其他管理员可审核该文章");
        assertFalse(otherView.isCanEdit());
        assertFalse(otherView.isCanDelete());
    }

    private void stubArticle(long authorId, String status) {
        when(articleMapper.selectById(ARTICLE_ID)).thenReturn(article(authorId, status));
    }

    private void stubAdmin(long userId) {
        when(userMapper.selectById(userId)).thenReturn(user(userId, "ADMIN"));
    }

    private CommunityArticle article(long authorId, String status) {
        CommunityArticle a = new CommunityArticle();
        a.setId(ARTICLE_ID);
        a.setUserId(authorId);
        a.setStatus(status);
        a.setTitle("测试文章");
        a.setSummary("测试摘要");
        a.setContent("# 测试正文");
        a.setCategory("其他");
        a.setLikeCount(0);
        a.setFavoriteCount(0);
        a.setCommentCount(0);
        a.setViewCount(0);
        a.setAiGenerated(0);
        return a;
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
}
