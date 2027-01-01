package com.aitravel.modules.moderation.service;

import com.aitravel.common.api.ErrorCode;
import com.aitravel.common.api.PageResult;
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
import com.aitravel.modules.notification.service.NotificationService;
import com.aitravel.modules.user.entity.User;
import com.aitravel.modules.user.mapper.UserMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 待人工复核评论（S2-4）：命中 HOLD 规则的评论进入 PENDING，由非涉事审核员人工通过或驳回。
 *
 * <p>规则只负责拦截/提示，这里才是人工裁决：通过→发布并计数；驳回→必填原因、隐藏、生成
 * COMMENT_REMOVE 处置记录（origin=SCAN）供评论作者按 S2-3 流程申诉。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CommentModerationService {

    private static final long MAX_PAGE_SIZE = 50;
    private static final int MAX_NOTE = 300;

    private final CommunityCommentMapper commentMapper;
    private final CommunityArticleMapper articleMapper;
    private final UserMapper userMapper;
    private final ContentScreeningService screeningService;
    private final ModerationRecorder recorder;
    private final NotificationService notificationService;

    @Transactional(readOnly = true)
    public PageResult<PendingCommentVO> pendingComments(long page, long size) {
        User reviewer = requireReviewer();
        long safePage = Math.max(page, 1);
        long safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        IPage<CommunityComment> result = commentMapper.selectPage(new Page<>(safePage, safeSize),
                Wrappers.<CommunityComment>lambdaQuery()
                        .eq(CommunityComment::getStatus, CommunityComment.PENDING)
                        .orderByAsc(CommunityComment::getCreateTime)
                        .orderByAsc(CommunityComment::getId));
        List<CommunityComment> comments = result.getRecords();
        if (comments.isEmpty()) {
            return PageResult.of(List.of(), result.getTotal(), safePage, safeSize);
        }
        Set<Long> articleIds = new HashSet<>();
        Set<Long> userIds = new HashSet<>();
        List<Long> commentIds = new ArrayList<>();
        for (CommunityComment c : comments) {
            commentIds.add(c.getId());
            articleIds.add(c.getArticleId());
            userIds.add(c.getUserId());
        }
        Map<Long, CommunityArticle> articles = loadArticles(articleIds);
        Map<Long, User> users = loadUsers(userIds);
        Map<Long, ModerationScan> scans = screeningService.latestFor(
                ContentScreeningService.TARGET_COMMENT, commentIds);
        List<PendingCommentVO> vos = new ArrayList<>(comments.size());
        for (CommunityComment c : comments) {
            vos.add(toVO(c, articles.get(c.getArticleId()), users, scans.get(c.getId()), reviewer));
        }
        return PageResult.of(vos, result.getTotal(), safePage, safeSize);
    }

    @Transactional(rollbackFor = Exception.class)
    public PendingCommentVO reviewComment(Long commentId, CommentReviewRequest req) {
        User reviewer = requireReviewer();
        String decision = upper(req.getDecision());
        if (!"APPROVE".equals(decision) && !"REJECT".equals(decision)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "decision 只能是 APPROVE 或 REJECT");
        }
        String note = req.getNote() == null ? null : req.getNote().trim().replace("\u0000", "");
        if (note != null && note.isEmpty()) {
            note = null;
        }
        if (note != null && note.length() > MAX_NOTE) {
            throw new BizException(ErrorCode.BAD_REQUEST, "复核说明最多 300 个字符");
        }
        if ("REJECT".equals(decision) && note == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "驳回原因不能为空");
        }

        CommunityComment comment = commentMapper.selectRawById(commentId);
        if (comment == null) {
            throw new BizException(ErrorCode.COMMUNITY_COMMENT_NOT_FOUND);
        }
        if (comment.getDeleted() != null && comment.getDeleted() == 1
                || !CommunityComment.PENDING.equals(comment.getStatus())) {
            throw new BizException(ErrorCode.MODERATION_TARGET_STATE_INVALID,
                    "该评论已复核或已删除，请刷新队列");
        }
        CommunityArticle article = comment.getArticleId() == null ? null
                : articleMapper.selectById(comment.getArticleId());
        assertNotInvolved(reviewer, comment, article);

        ModerationScan scan = screeningService.latest(
                ContentScreeningService.TARGET_COMMENT, commentId);
        String version = scan == null ? ContentScreeningService.UNAVAILABLE : scan.getRulesetVersion();
        LocalDateTime now = LocalDateTime.now();
        if ("APPROVE".equals(decision)) {
            int updated = commentMapper.approvePendingById(commentId, reviewer.getId(), now);
            if (updated != 1) {
                throw new BizException(ErrorCode.MODERATION_TARGET_STATE_INVALID,
                        "该评论已复核或已删除，请刷新队列");
            }
            if (article != null) {
                articleMapper.changeCommentCount(comment.getArticleId(), 1);
            }
            recorder.audit(reviewer.getId(), ModerationAuditLog.COMMENT_APPROVE,
                    ModerationAuditLog.TARGET_COMMENT, commentId, comment.getArticleId(), comment.getUserId(),
                    note, CommunityComment.PENDING, CommunityComment.PUBLISHED,
                    "origin=SCAN; rulesetVersion=" + version);
            notificationService.communityCommentApproved(comment.getUserId(), commentId, comment.getArticleId(),
                    articleTitle(comment, article));
        } else {
            int updated = commentMapper.rejectPendingById(commentId, reviewer.getId(), note, now);
            if (updated != 1) {
                throw new BizException(ErrorCode.MODERATION_TARGET_STATE_INVALID,
                        "该评论已复核或已删除，请刷新队列");
            }
            ModerationAction action = recorder.createAction(ModerationAction.COMMENT_REMOVE,
                    ModerationAuditLog.TARGET_COMMENT, commentId, comment.getArticleId(), comment.getUserId(),
                    reviewer.getId(), ModerationAction.ORIGIN_SCAN, null, note,
                    ModerationAction.BEFORE_PENDING, ModerationAction.AFTER_REMOVED, now);
            recorder.audit(reviewer.getId(), ModerationAuditLog.COMMENT_REMOVE,
                    ModerationAuditLog.TARGET_COMMENT, commentId, comment.getArticleId(), comment.getUserId(),
                    note, ModerationAction.BEFORE_PENDING, ModerationAction.AFTER_REMOVED,
                    "origin=SCAN; rulesetVersion=" + version + "; actionId=" + action.getId());
            notificationService.communityCommentRejected(comment.getUserId(), commentId, comment.getArticleId(),
                    articleTitle(comment, article), note);
        }
        log.info("待审评论人工复核 commentId={} decision={} reviewerId={}",
                commentId, decision, reviewer.getId());
        CommunityComment refreshed = commentMapper.selectRawById(commentId);
        Map<Long, User> users = loadUsers(Set.of(Objects.requireNonNullElse(comment.getUserId(), 0L)));
        return toVO(refreshed, article, users, scan, reviewer);
    }

    // ---------------- 内部 ----------------

    private PendingCommentVO toVO(CommunityComment comment, CommunityArticle article, Map<Long, User> users,
                                  ModerationScan scan, User reviewer) {
        PendingCommentVO vo = new PendingCommentVO();
        vo.setId(comment.getId());
        vo.setArticleId(comment.getArticleId());
        vo.setArticleTitle(articleTitle(comment, article));
        vo.setAuthorId(comment.getUserId());
        vo.setAuthorName(displayName(users.get(comment.getUserId())));
        vo.setContent(comment.getContent());
        vo.setStatus(comment.getStatus());
        vo.setRejectReason(comment.getRejectReason());
        vo.setCreateTime(comment.getCreateTime());
        vo.setReviewedAt(comment.getReviewedAt());
        if (scan != null) {
            vo.setRiskLevel(scan.getRiskLevel());
            vo.setRuleVersion(scan.getRulesetVersion());
            vo.setHits(screeningService.toHitVOs(scan));
        } else {
            vo.setHits(List.of());
        }
        String blocked = reviewBlockedReason(reviewer, comment, article);
        vo.setReviewBlockedReason(blocked);
        vo.setCanReview(CommunityComment.PENDING.equals(comment.getStatus()) && blocked == null);
        return vo;
    }

    private void assertNotInvolved(User reviewer, CommunityComment comment, CommunityArticle article) {
        if (Objects.equals(reviewer.getId(), comment.getUserId())) {
            throw new BizException(ErrorCode.MODERATION_CONFLICT_OF_INTEREST, "不能复核自己的评论");
        }
        if (article != null && Objects.equals(reviewer.getId(), article.getUserId())) {
            throw new BizException(ErrorCode.MODERATION_CONFLICT_OF_INTEREST, "不能复核自己文章下的评论");
        }
    }

    private String reviewBlockedReason(User reviewer, CommunityComment comment, CommunityArticle article) {
        if (!CommunityComment.PENDING.equals(comment.getStatus())) {
            return null;
        }
        if (Objects.equals(reviewer.getId(), comment.getUserId())) {
            return "本人评论，需由其他审核员复核";
        }
        if (article != null && Objects.equals(reviewer.getId(), article.getUserId())) {
            return "本人文章的评论，需由其他审核员复核";
        }
        return null;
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

    private Map<Long, CommunityArticle> loadArticles(Set<Long> ids) {
        Set<Long> clean = new HashSet<>();
        for (Long id : ids) {
            if (id != null) {
                clean.add(id);
            }
        }
        if (clean.isEmpty()) {
            return Map.of();
        }
        Map<Long, CommunityArticle> map = new HashMap<>();
        for (CommunityArticle article : articleMapper.selectBatchIds(clean)) {
            map.put(article.getId(), article);
        }
        return map;
    }

    private Map<Long, User> loadUsers(Set<Long> ids) {
        Set<Long> clean = new HashSet<>();
        for (Long id : ids) {
            if (id != null) {
                clean.add(id);
            }
        }
        if (clean.isEmpty()) {
            return Map.of();
        }
        Map<Long, User> map = new HashMap<>();
        for (User user : userMapper.selectBatchIds(clean)) {
            map.put(user.getId(), user);
        }
        return map;
    }

    private String articleTitle(CommunityComment comment, CommunityArticle article) {
        if (article != null && article.getTitle() != null && !article.getTitle().isBlank()) {
            return article.getTitle();
        }
        return comment.getArticleId() == null ? null : "文章 #" + comment.getArticleId();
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

    private String upper(String value) {
        return value == null ? null : value.trim().toUpperCase();
    }
}
