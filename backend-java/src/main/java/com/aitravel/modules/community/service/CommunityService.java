package com.aitravel.modules.community.service;

import com.aitravel.common.api.ErrorCode;
import com.aitravel.common.api.PageResult;
import com.aitravel.common.exception.BizException;
import com.aitravel.modules.community.dto.ArticleDetailVO;
import com.aitravel.modules.community.dto.ArticleRequest;
import com.aitravel.modules.community.dto.ArticleSummaryVO;
import com.aitravel.modules.community.dto.CommentRequest;
import com.aitravel.modules.community.dto.CommunityCommentVO;
import com.aitravel.modules.community.dto.ReactionVO;
import com.aitravel.modules.community.entity.CommunityArticle;
import com.aitravel.modules.community.entity.CommunityComment;
import com.aitravel.modules.community.entity.CommunityFavorite;
import com.aitravel.modules.community.entity.CommunityLike;
import com.aitravel.modules.community.mapper.CommunityArticleMapper;
import com.aitravel.modules.community.mapper.CommunityCommentMapper;
import com.aitravel.modules.community.mapper.CommunityFavoriteMapper;
import com.aitravel.modules.community.mapper.CommunityLikeMapper;
import com.aitravel.modules.moderation.entity.ModerationAction;
import com.aitravel.modules.moderation.entity.ModerationAuditLog;
import com.aitravel.modules.moderation.entity.ModerationScan;
import com.aitravel.modules.moderation.service.ContentScreeningService;
import com.aitravel.modules.moderation.service.ModerationRecorder;
import com.aitravel.modules.notification.service.NotificationService;
import com.aitravel.modules.plan.service.PlanService;
import com.aitravel.modules.user.entity.User;
import com.aitravel.modules.user.mapper.UserMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 社区模块业务：文章生命周期、先审后发、互动与由已完成行程生成草稿。
 *
 * <p>权限一律在此按当前用户重新查库校验：作者只能改/提交自己的文章，管理员以 t_user.role 为准，
 * 不信任 JWT 里的旧角色声明。所有对文章状态/计数的写操作在事务内完成。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CommunityService {

    private static final long MAX_PAGE_SIZE = 50;
    private static final Set<String> STATUSES = Set.of(
            CommunityArticle.DRAFT, CommunityArticle.PENDING, CommunityArticle.PUBLISHED,
            CommunityArticle.REJECTED, CommunityArticle.ARCHIVED);

    private final CommunityArticleMapper articleMapper;
    private final CommunityCommentMapper commentMapper;
    private final CommunityLikeMapper likeMapper;
    private final CommunityFavoriteMapper favoriteMapper;
    private final UserMapper userMapper;
    private final PlanService planService;
    private final ModerationRecorder moderationRecorder;
    private final ContentScreeningService contentScreeningService;
    private final NotificationService notificationService;

    // ---------------- 查询 ----------------

    @Transactional(readOnly = true)
    public PageResult<ArticleSummaryVO> listPublished(Long viewerId, long page, long size,
                                                      String category, String keyword, String sort) {
        long safePage = Math.max(page, 1);
        long safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        var query = Wrappers.<CommunityArticle>lambdaQuery()
                .eq(CommunityArticle::getStatus, CommunityArticle.PUBLISHED)
                .eq(CommunityArticle::getPendingDeletion, 0);
        if (category != null && !category.isBlank()) {
            query.eq(CommunityArticle::getCategory, category.trim());
        }
        if (keyword != null && !keyword.isBlank()) {
            String k = keyword.trim();
            if (k.length() > 50) {
                k = k.substring(0, 50);
            }
            final String kw = k;
            query.and(w -> w.like(CommunityArticle::getTitle, kw)
                    .or().like(CommunityArticle::getSummary, kw)
                    .or().like(CommunityArticle::getTags, kw));
        }
        if ("hot".equalsIgnoreCase(sort)) {
            query.orderByDesc(CommunityArticle::getLikeCount)
                    .orderByDesc(CommunityArticle::getFavoriteCount)
                    .orderByDesc(CommunityArticle::getCommentCount)
                    .orderByDesc(CommunityArticle::getPublishedAt)
                    .orderByDesc(CommunityArticle::getId);
        } else {
            query.orderByDesc(CommunityArticle::getPublishedAt)
                    .orderByDesc(CommunityArticle::getId);
        }
        IPage<CommunityArticle> result = articleMapper.selectPage(new Page<>(safePage, safeSize), query);
        return PageResult.of(mapSummaries(result.getRecords(), viewerId), result.getTotal(), safePage, safeSize);
    }

    @Transactional(readOnly = true)
    public PageResult<ArticleSummaryVO> listMine(Long userId, long page, long size, String status) {
        long safePage = Math.max(page, 1);
        long safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        var query = Wrappers.<CommunityArticle>lambdaQuery().eq(CommunityArticle::getUserId, userId);
        if (status != null && !status.isBlank()) {
            String normalized = status.trim().toUpperCase();
            if (!STATUSES.contains(normalized)) {
                throw new BizException(ErrorCode.BAD_REQUEST, "文章状态不合法");
            }
            query.eq(CommunityArticle::getStatus, normalized);
        }
        query.orderByDesc(CommunityArticle::getUpdateTime).orderByDesc(CommunityArticle::getId);
        IPage<CommunityArticle> result = articleMapper.selectPage(new Page<>(safePage, safeSize), query);
        return PageResult.of(mapSummaries(result.getRecords(), userId), result.getTotal(), safePage, safeSize);
    }

    @Transactional(readOnly = true)
    public PageResult<ArticleSummaryVO> listFavorites(Long userId, long page, long size) {
        long safePage = Math.max(page, 1);
        long safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        IPage<CommunityFavorite> favPage = favoriteMapper.selectPage(new Page<>(safePage, safeSize),
                Wrappers.<CommunityFavorite>lambdaQuery()
                        .eq(CommunityFavorite::getUserId, userId)
                        .orderByDesc(CommunityFavorite::getCreateTime)
                        .orderByDesc(CommunityFavorite::getId));
        List<Long> ids = favPage.getRecords().stream().map(CommunityFavorite::getArticleId).toList();
        if (ids.isEmpty()) {
            return PageResult.of(List.of(), favPage.getTotal(), safePage, safeSize);
        }
        Map<Long, CommunityArticle> byId = articleMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(CommunityArticle::getId, Function.identity()));
        List<CommunityArticle> ordered = new ArrayList<>();
        for (CommunityFavorite fav : favPage.getRecords()) {
            CommunityArticle a = byId.get(fav.getArticleId());
            if (a != null && CommunityArticle.PUBLISHED.equals(a.getStatus())
                    && !Integer.valueOf(1).equals(a.getPendingDeletion())) {
                ordered.add(a);
            }
        }
        return PageResult.of(mapSummaries(ordered, userId), favPage.getTotal(), safePage, safeSize);
    }

    /**
     * 审核队列。status 默认 PENDING；ALL 表示全部状态。
     * ADMIN 与 COMMUNITY_MODERATOR 可访问（服务端查库角色）。
     */
    @Transactional(readOnly = true)
    public PageResult<ArticleSummaryVO> adminList(Long adminId, long page, long size, String status) {
        requireReviewer(adminId);
        long safePage = Math.max(page, 1);
        long safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        var query = Wrappers.<CommunityArticle>lambdaQuery()
                .eq(CommunityArticle::getPendingDeletion, 0);
        String normalized = status == null || status.isBlank() ? CommunityArticle.PENDING : status.trim().toUpperCase();
        if (!"ALL".equals(normalized)) {
            if (!STATUSES.contains(normalized)) {
                throw new BizException(ErrorCode.BAD_REQUEST, "文章状态不合法");
            }
            query.eq(CommunityArticle::getStatus, normalized);
        }
        query.orderByDesc(CommunityArticle::getUpdateTime).orderByDesc(CommunityArticle::getId);
        IPage<CommunityArticle> result = articleMapper.selectPage(new Page<>(safePage, safeSize), query);
        List<ArticleSummaryVO> vos = mapSummaries(result.getRecords(), adminId);
        attachScreeningHints(result.getRecords().stream().map(CommunityArticle::getId).toList(), vos);
        return PageResult.of(vos, result.getTotal(), safePage, safeSize);
    }

    /**
     * 文章详情：公开文章任何人可读；非公开文章仅作者/管理员可读。
     * 公开文章每次打开累加一次阅读数；草稿/待审/驳回不会累加。
     */
    @Transactional
    public ArticleDetailVO detail(Long id, Long viewerId) {
        CommunityArticle article = requireArticle(id);
        boolean reviewer = isReviewer(viewerId);
        boolean pendingDeletion = Integer.valueOf(1).equals(article.getPendingDeletion());
        if (pendingDeletion && !reviewer) {
            throw new BizException(ErrorCode.COMMUNITY_ARTICLE_NOT_FOUND);
        }
        if (!CommunityArticle.PUBLISHED.equals(article.getStatus())
                && !Objects.equals(article.getUserId(), viewerId) && !reviewer) {
            throw new BizException(ErrorCode.COMMUNITY_ARTICLE_NOT_FOUND);
        }
        if (CommunityArticle.PUBLISHED.equals(article.getStatus()) && !pendingDeletion) {
            articleMapper.incrementViewCount(id);
            article.setViewCount(nvl(article.getViewCount()) + 1);
        }
        ArticleDetailVO vo = buildDetail(article, viewerId, reviewer);
        if (reviewer) {
            attachScreeningHints(List.of(article.getId()), List.of(vo));
        }
        return vo;
    }

    @Transactional(readOnly = true)
    public PageResult<CommunityCommentVO> listComments(Long articleId, Long viewerId, long page, long size) {
        CommunityArticle article = requireArticle(articleId);
        if (Integer.valueOf(1).equals(article.getPendingDeletion()) && !isReviewer(viewerId)) {
            throw new BizException(ErrorCode.COMMUNITY_ARTICLE_NOT_FOUND);
        }
        if (!CommunityArticle.PUBLISHED.equals(article.getStatus())
                && !Objects.equals(article.getUserId(), viewerId) && !isReviewer(viewerId)) {
            throw new BizException(ErrorCode.COMMUNITY_ARTICLE_NOT_FOUND);
        }
        long safePage = Math.max(page, 1);
        long safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        IPage<CommunityComment> result = commentMapper.selectPage(new Page<>(safePage, safeSize),
                Wrappers.<CommunityComment>lambdaQuery()
                        .eq(CommunityComment::getArticleId, articleId)
                        .eq(CommunityComment::getStatus, CommunityComment.PUBLISHED)
                        .eq(CommunityComment::getPendingDeletion, 0)
                        .orderByDesc(CommunityComment::getCreateTime)
                        .orderByDesc(CommunityComment::getId));
        return PageResult.of(mapComments(result.getRecords()), result.getTotal(), safePage, safeSize);
    }

    // ---------------- 作者写操作 ----------------

    @Transactional
    public ArticleDetailVO createArticle(Long userId, ArticleRequest req) {
        Normalized n = normalize(req);
        CommunityArticle a = new CommunityArticle();
        a.setUserId(userId);
        a.setTitle(n.title());
        a.setSummary(n.summary());
        a.setContent(n.content());
        a.setCategory(n.category());
        a.setDestination(n.destination());
        a.setDays(n.days());
        a.setTags(n.tags());
        a.setAiGenerated(0);
        a.setStatus(CommunityArticle.DRAFT);
        a.setViewCount(0);
        a.setLikeCount(0);
        a.setFavoriteCount(0);
        a.setCommentCount(0);
        articleMapper.insert(a);
        log.info("社区文章新建 draft articleId={} userId={}", a.getId(), userId);
        return detail(a.getId(), userId);
    }

    /**
     * 作者编辑：仅 DRAFT / REJECTED 可编辑。被驳回的文章编辑后回到草稿，
     * 清空驳回原因/审核信息；发布/待审核/已下架文章拒绝编辑。
     */
    @Transactional
    public ArticleDetailVO updateArticle(Long userId, Long id, ArticleRequest req) {
        CommunityArticle article = requireOwned(id, userId);
        if (!CommunityArticle.DRAFT.equals(article.getStatus())
                && !CommunityArticle.REJECTED.equals(article.getStatus())) {
            throw new BizException(ErrorCode.COMMUNITY_ARTICLE_STATE_INVALID,
                    "只有草稿或被驳回的文章可以编辑");
        }
        Normalized n = normalize(req);
        LocalDateTime now = LocalDateTime.now();
        articleMapper.update(null, Wrappers.<CommunityArticle>lambdaUpdate()
                .eq(CommunityArticle::getId, id)
                .set(CommunityArticle::getTitle, n.title())
                .set(CommunityArticle::getSummary, n.summary())
                .set(CommunityArticle::getContent, n.content())
                .set(CommunityArticle::getCategory, n.category())
                .set(CommunityArticle::getDestination, n.destination())
                .set(CommunityArticle::getDays, n.days())
                .set(CommunityArticle::getTags, n.tags())
                .set(CommunityArticle::getStatus, CommunityArticle.DRAFT)
                .set(CommunityArticle::getRejectReason, null)
                .set(CommunityArticle::getSubmittedAt, null)
                .set(CommunityArticle::getReviewedAt, null)
                .set(CommunityArticle::getReviewedBy, null)
                .set(CommunityArticle::getPublishedAt, null)
                .set(CommunityArticle::getUpdateTime, now));
        return detail(id, userId);
    }

    @Transactional
    public ArticleDetailVO submitArticle(Long userId, Long id) {
        CommunityArticle article = requireOwned(id, userId);
        if (!CommunityArticle.DRAFT.equals(article.getStatus())
                && !CommunityArticle.REJECTED.equals(article.getStatus())) {
            throw new BizException(ErrorCode.COMMUNITY_ARTICLE_STATE_INVALID,
                    "只有草稿或被驳回的文章可以提交审核");
        }
        if (isBlank(article.getTitle()) || isBlank(article.getContent()) || isBlank(article.getCategory())) {
            throw new BizException(ErrorCode.BAD_REQUEST, "标题、正文与分类不能为空");
        }
        ContentScreeningService.ScanResult screening = contentScreeningService.evaluate(articleScanText(article));
        LocalDateTime now = LocalDateTime.now();
        articleMapper.update(null, Wrappers.<CommunityArticle>lambdaUpdate()
                .eq(CommunityArticle::getId, id)
                .set(CommunityArticle::getStatus, CommunityArticle.PENDING)
                .set(CommunityArticle::getSubmittedAt, now)
                .set(CommunityArticle::getRejectReason, null)
                .set(CommunityArticle::getReviewedAt, null)
                .set(CommunityArticle::getReviewedBy, null)
                .set(CommunityArticle::getPublishedAt, null)
                .set(CommunityArticle::getUpdateTime, now));
        contentScreeningService.record(screening, ContentScreeningService.TARGET_ARTICLE, id, id, userId);
        log.info("社区文章提交审核 articleId={} userId={} auxRisk={} auxHold={}",
                id, userId, screening.riskLevel(), screening.hold());
        return detail(id, userId);
    }

    @Transactional
    public void deleteArticle(Long userId, Long id) {
        CommunityArticle article = requireOwned(id, userId);
        articleMapper.deleteById(id);
        log.info("社区文章删除 articleId={} userId={} status={}", id, userId, article.getStatus());
    }

    /**
     * 由本人已完成的行程显式生成游记草稿。只创建 DRAFT，绝不公布；
     * 标记 ai_generated=1，正文只引用计划已有内容（预算用 FactField.display）。
     */
    @Transactional
    public ArticleDetailVO createFromPlan(Long userId, Long planId) {
        JsonNode plan = planService.detail(planId, userId);
        if (!"COMPLETED".equals(plan.path("status").asText())) {
            throw new BizException(ErrorCode.COMMUNITY_PLAN_NOT_COMPLETED);
        }
        JsonNode basic = plan.path("basic");
        String suffix = " · 游记";
        String base = plan.path("title").asText("").replaceAll("\\s+", " ").trim();
        if (base.isEmpty()) {
            base = "我的旅行";
        }
        int maxBase = 100 - suffix.length();
        if (base.length() > maxBase) {
            base = base.substring(0, maxBase - 1) + "…";
        }
        String title = base + suffix;
        int days = basic.path("days").asInt(0);
        String dest = basic.path("destination").asText("").trim();
        String summary = days > 0 && !dest.isEmpty()
                ? "用 " + days + " 天走完 " + dest + " 的旅行记录。"
                : "一份已完成行程的旅行记录。";
        String destination = dest.isEmpty() ? null : (dest.length() > 64 ? dest.substring(0, 64) : dest);

        CommunityArticle a = new CommunityArticle();
        a.setUserId(userId);
        a.setPlanId(planId);
        a.setTitle(title);
        a.setSummary(CommunityContent.normalizeSummary(summary, null));
        a.setContent(CommunityContent.planToMarkdown(plan));
        a.setCategory("行程灵感");
        a.setDestination(destination);
        a.setDays(days > 0 && days <= 60 ? days : null);
        a.setTags("");
        a.setAiGenerated(1);
        a.setStatus(CommunityArticle.DRAFT);
        a.setViewCount(0);
        a.setLikeCount(0);
        a.setFavoriteCount(0);
        a.setCommentCount(0);
        articleMapper.insert(a);
        log.info("从已完成行程生成游记草稿 articleId={} planId={} userId={}", a.getId(), planId, userId);
        return detail(a.getId(), userId);
    }

    // ---------------- 点赞 / 收藏 ----------------

    @Transactional
    public ReactionVO like(Long userId, Long articleId) {
        requirePublished(articleId);
        if (!isLiked(userId, articleId)) {
            CommunityLike like = new CommunityLike();
            like.setArticleId(articleId);
            like.setUserId(userId);
            try {
                likeMapper.insert(like);
                articleMapper.changeLikeCount(articleId, 1);
            } catch (DuplicateKeyException e) {
                // 并发重复点赞：唯一索引兜底，视为已经点过，不重复增加计数
                log.debug("社区点赞并发重复 articleId={} userId={}", articleId, userId);
            }
        }
        return reaction(articleId, userId);
    }

    @Transactional
    public ReactionVO unlike(Long userId, Long articleId) {
        requireArticle(articleId);
        int removed = likeMapper.delete(Wrappers.<CommunityLike>lambdaQuery()
                .eq(CommunityLike::getArticleId, articleId)
                .eq(CommunityLike::getUserId, userId));
        if (removed > 0) {
            articleMapper.changeLikeCount(articleId, -removed);
        }
        return reaction(articleId, userId);
    }

    @Transactional
    public ReactionVO favorite(Long userId, Long articleId) {
        requirePublished(articleId);
        if (!isFavorited(userId, articleId)) {
            CommunityFavorite favorite = new CommunityFavorite();
            favorite.setArticleId(articleId);
            favorite.setUserId(userId);
            try {
                favoriteMapper.insert(favorite);
                articleMapper.changeFavoriteCount(articleId, 1);
            } catch (DuplicateKeyException e) {
                log.debug("社区收藏并发重复 articleId={} userId={}", articleId, userId);
            }
        }
        return reaction(articleId, userId);
    }

    @Transactional
    public ReactionVO unfavorite(Long userId, Long articleId) {
        requireArticle(articleId);
        int removed = favoriteMapper.delete(Wrappers.<CommunityFavorite>lambdaQuery()
                .eq(CommunityFavorite::getArticleId, articleId)
                .eq(CommunityFavorite::getUserId, userId));
        if (removed > 0) {
            articleMapper.changeFavoriteCount(articleId, -removed);
        }
        return reaction(articleId, userId);
    }

    // ---------------- 评论 ----------------

    @Transactional
    public CommunityCommentVO addComment(Long userId, Long articleId, CommentRequest req) {
        requirePublished(articleId);
        String content = req.getContent() == null ? "" : req.getContent().trim();
        if (content.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "评论内容不能为空");
        }
        ContentScreeningService.ScanResult screening = contentScreeningService.evaluate(content);
        boolean hold = screening.hold();
        CommunityComment comment = new CommunityComment();
        comment.setArticleId(articleId);
        comment.setUserId(userId);
        comment.setContent(content);
        comment.setStatus(hold ? CommunityComment.PENDING : CommunityComment.PUBLISHED);
        commentMapper.insert(comment);
        contentScreeningService.record(screening, ContentScreeningService.TARGET_COMMENT,
                comment.getId(), articleId, userId);
        if (!hold) {
            articleMapper.changeCommentCount(articleId, 1);
        }
        log.info("社区评论新增 articleId={} commentId={} userId={} status={} auxRisk={}",
                articleId, comment.getId(), userId, comment.getStatus(), screening.riskLevel());
        return mapComments(List.of(comment)).get(0);
    }

    @Transactional
    public void deleteComment(Long userId, Long commentId) {
        CommunityComment comment = commentMapper.selectById(commentId);
        if (comment == null || Integer.valueOf(1).equals(comment.getPendingDeletion())) {
            throw new BizException(ErrorCode.COMMUNITY_COMMENT_NOT_FOUND);
        }
        CommunityArticle article = articleMapper.selectById(comment.getArticleId());
        boolean articleAuthor = article != null && Objects.equals(article.getUserId(), userId);
        if (!Objects.equals(comment.getUserId(), userId) && !articleAuthor && !isAdmin(userId)) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权删除该评论");
        }
        boolean wasPublished = comment.getStatus() == null
                || CommunityComment.PUBLISHED.equals(comment.getStatus());
        String beforeStatus = comment.getStatus() == null ? CommunityComment.PUBLISHED : comment.getStatus();
        LocalDateTime now = LocalDateTime.now();
        int removed = commentMapper.softDeleteById(commentId, now);
        if (removed != 1) {
            throw new BizException(ErrorCode.COMMUNITY_COMMENT_NOT_FOUND, "评论已被删除");
        }
        if (article != null && wasPublished) {
            articleMapper.changeCommentCount(comment.getArticleId(), -1);
        }
        // 评论作者自删不生成处置记录；文章作者/管理员删除他人评论视为处置，评论作者可申诉。
        if (!Objects.equals(comment.getUserId(), userId)) {
            ModerationAction action = moderationRecorder.createAction(ModerationAction.COMMENT_REMOVE,
                    ModerationAuditLog.TARGET_COMMENT, commentId, comment.getArticleId(), comment.getUserId(),
                    userId, ModerationAction.ORIGIN_DIRECT, null, null,
                    beforeStatus, ModerationAction.AFTER_REMOVED, now);
            moderationRecorder.audit(userId, ModerationAuditLog.COMMENT_REMOVE,
                    ModerationAuditLog.TARGET_COMMENT, commentId, comment.getArticleId(), comment.getUserId(),
                    null, beforeStatus, ModerationAction.AFTER_REMOVED,
                    "origin=DIRECT; actionId=" + action.getId());
            notificationService.communityCommentRemoved(comment.getUserId(), commentId, comment.getArticleId(),
                    article == null ? null : article.getTitle(), null);
        }
        log.info("社区评论删除 commentId={} articleId={} byUserId={}", commentId, comment.getArticleId(), userId);
    }

    // ---------------- 管理员审核 ----------------

    @Transactional
    public void approve(Long adminId, Long articleId) {
        requireReviewer(adminId);
        CommunityArticle article = requireArticle(articleId);
        rejectSelfReview(article, adminId);
        if (!CommunityArticle.PENDING.equals(article.getStatus())) {
            throw new BizException(ErrorCode.COMMUNITY_ARTICLE_STATE_INVALID,
                    "只有待审核文章可以通过");
        }
        LocalDateTime now = LocalDateTime.now();
        int updated = articleMapper.update(null, Wrappers.<CommunityArticle>lambdaUpdate()
                .eq(CommunityArticle::getId, articleId)
                .eq(CommunityArticle::getStatus, CommunityArticle.PENDING)
                .set(CommunityArticle::getStatus, CommunityArticle.PUBLISHED)
                .set(CommunityArticle::getPublishedAt, now)
                .set(CommunityArticle::getReviewedAt, now)
                .set(CommunityArticle::getReviewedBy, adminId)
                .set(CommunityArticle::getRejectReason, null)
                .set(CommunityArticle::getUpdateTime, now));
        if (updated != 1) {
            throw new BizException(ErrorCode.COMMUNITY_ARTICLE_STATE_INVALID, "文章状态已变化，请刷新后重试");
        }
        moderationRecorder.audit(adminId, ModerationAuditLog.ARTICLE_APPROVE, ModerationAuditLog.TARGET_ARTICLE,
                articleId, articleId, article.getUserId(), null,
                CommunityArticle.PENDING, CommunityArticle.PUBLISHED, null);
        notificationService.communityArticlePublished(article.getUserId(), articleId, article.getTitle());
        log.info("社区文章审核通过 articleId={} adminId={}", articleId, adminId);
    }

    @Transactional
    public void reject(Long adminId, Long articleId, String reason) {
        requireReviewer(adminId);
        String text = reason == null ? "" : reason.trim();
        if (text.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "驳回原因不能为空");
        }
        if (text.length() > 300) {
            text = text.substring(0, 300);
        }
        CommunityArticle article = requireArticle(articleId);
        rejectSelfReview(article, adminId);
        if (!CommunityArticle.PENDING.equals(article.getStatus())) {
            throw new BizException(ErrorCode.COMMUNITY_ARTICLE_STATE_INVALID,
                    "只有待审核文章可以驳回");
        }
        LocalDateTime now = LocalDateTime.now();
        int updated = articleMapper.update(null, Wrappers.<CommunityArticle>lambdaUpdate()
                .eq(CommunityArticle::getId, articleId)
                .eq(CommunityArticle::getStatus, CommunityArticle.PENDING)
                .set(CommunityArticle::getStatus, CommunityArticle.REJECTED)
                .set(CommunityArticle::getRejectReason, text)
                .set(CommunityArticle::getReviewedAt, now)
                .set(CommunityArticle::getReviewedBy, adminId)
                .set(CommunityArticle::getPublishedAt, null)
                .set(CommunityArticle::getUpdateTime, now));
        if (updated != 1) {
            throw new BizException(ErrorCode.COMMUNITY_ARTICLE_STATE_INVALID, "文章状态已变化，请刷新后重试");
        }
        moderationRecorder.audit(adminId, ModerationAuditLog.ARTICLE_REJECT, ModerationAuditLog.TARGET_ARTICLE,
                articleId, articleId, article.getUserId(), text,
                CommunityArticle.PENDING, CommunityArticle.REJECTED, null);
        notificationService.communityArticleRejected(article.getUserId(), articleId, article.getTitle(), text);
        log.info("社区文章驳回 articleId={} adminId={}", articleId, adminId);
    }

    @Transactional
    public void takedown(Long adminId, Long articleId, String reason) {
        requireReviewer(adminId);
        CommunityArticle article = requireArticle(articleId);
        rejectSelfReview(article, adminId);
        if (!CommunityArticle.PUBLISHED.equals(article.getStatus())) {
            throw new BizException(ErrorCode.COMMUNITY_ARTICLE_STATE_INVALID,
                    "只有已发布文章可以下架");
        }
        String text = reason == null ? null : reason.trim();
        if (text != null && text.isEmpty()) {
            text = null;
        }
        if (text != null && text.length() > 300) {
            text = text.substring(0, 300);
        }
        LocalDateTime now = LocalDateTime.now();
        int updated = articleMapper.takedownIfPublished(articleId, adminId, text, now);
        if (updated != 1) {
            throw new BizException(ErrorCode.COMMUNITY_ARTICLE_STATE_INVALID, "文章状态已变化，请刷新后重试");
        }
        // 直接下架也生成处置记录，被下架作者可在 7 天内申诉。
        ModerationAction action = moderationRecorder.createAction(ModerationAction.ARTICLE_TAKEDOWN,
                ModerationAuditLog.TARGET_ARTICLE, articleId, articleId, article.getUserId(), adminId,
                ModerationAction.ORIGIN_DIRECT, null, text, ModerationAction.BEFORE_PUBLISHED,
                ModerationAction.AFTER_ARCHIVED, now);
        moderationRecorder.audit(adminId, ModerationAuditLog.ARTICLE_TAKEDOWN, ModerationAuditLog.TARGET_ARTICLE,
                articleId, articleId, article.getUserId(), text, ModerationAction.BEFORE_PUBLISHED,
                ModerationAction.AFTER_ARCHIVED, "origin=DIRECT; actionId=" + action.getId());
        notificationService.communityArticleTakedown(article.getUserId(), articleId, article.getTitle(), text);
        log.info("社区文章下架 articleId={} adminId={}", articleId, adminId);
    }

    // ---------------- 内部工具 ----------------

    private Normalized normalize(ArticleRequest req) {
        String title = req.getTitle() == null ? "" : req.getTitle().trim();
        String content = req.getContent() == null ? "" : req.getContent().trim();
        if (title.isEmpty() || content.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "标题与正文不能为空");
        }
        if (title.length() > 100 || content.length() > 20000) {
            throw new BizException(ErrorCode.BAD_REQUEST, "标题或正文超过长度限制");
        }
        String category;
        String tags;
        try {
            category = CommunityContent.normalizeCategory(req.getCategory());
            tags = CommunityContent.joinTags(CommunityContent.normalizeTags(req.getTags()));
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.BAD_REQUEST, e.getMessage());
        }
        if (tags.length() > 255) {
            throw new BizException(ErrorCode.BAD_REQUEST, "标签总长度超过限制");
        }
        String destination = blankToNull(req.getDestination());
        if (destination != null && destination.length() > 64) {
            throw new BizException(ErrorCode.BAD_REQUEST, "目的地最多 64 个字符");
        }
        String summary = CommunityContent.normalizeSummary(req.getSummary(), content);
        return new Normalized(title, summary, content, category, destination, req.getDays(), tags);
    }

    private CommunityArticle requireArticle(Long id) {
        CommunityArticle article = articleMapper.selectById(id);
        if (article == null) {
            throw new BizException(ErrorCode.COMMUNITY_ARTICLE_NOT_FOUND);
        }
        return article;
    }

    private CommunityArticle requireOwned(Long id, Long userId) {
        CommunityArticle article = requireArticle(id);
        if (!Objects.equals(article.getUserId(), userId)) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权操作该文章");
        }
        return article;
    }

    private CommunityArticle requirePublished(Long id) {
        CommunityArticle article = requireArticle(id);
        if (!CommunityArticle.PUBLISHED.equals(article.getStatus())
                || Integer.valueOf(1).equals(article.getPendingDeletion())) {
            throw new BizException(ErrorCode.COMMUNITY_ARTICLE_STATE_INVALID,
                    "只有已发布文章支持该操作");
        }
        return article;
    }

    /**
     * 自审隔离：作者本人（即使拥有 ADMIN）不能通过/驳回/下架自己的文章。
     * 必须在状态机判定之前做，保证“自己的文章无论什么状态都不可审”；
     * 后续举报处理、申诉复核同样复用这条规则（S2 其余子任务）。
     */
    private void rejectSelfReview(CommunityArticle article, Long reviewerId) {
        if (Objects.equals(article.getUserId(), reviewerId)) {
            throw new BizException(ErrorCode.FORBIDDEN, "不能审核或处理自己的文章");
        }
    }

    private boolean isAdmin(Long userId) {
        if (userId == null) {
            return false;
        }
        User user = userMapper.selectById(userId);
        return user != null && "ADMIN".equalsIgnoreCase(user.getRole())
                && (user.getStatus() == null || user.getStatus() == 0);
    }

    /** 审核类角色：ADMIN 或 COMMUNITY_MODERATOR（仍须非作者本人，见 rejectSelfReview）。 */
    private boolean isReviewer(Long userId) {
        if (userId == null) {
            return false;
        }
        User user = userMapper.selectById(userId);
        if (user == null || (user.getStatus() != null && user.getStatus() != 0)) {
            return false;
        }
        String role = user.getRole() == null ? "" : user.getRole().toUpperCase();
        return "ADMIN".equals(role) || "COMMUNITY_MODERATOR".equals(role);
    }

    private void requireAdmin(Long userId) {
        if (!isAdmin(userId)) {
            throw new BizException(ErrorCode.FORBIDDEN, "需要管理员权限");
        }
    }

    private void requireReviewer(Long userId) {
        if (!isReviewer(userId)) {
            throw new BizException(ErrorCode.FORBIDDEN, "需要审核员或管理员权限");
        }
    }

    private boolean isLiked(Long userId, Long articleId) {
        return likeMapper.selectCount(Wrappers.<CommunityLike>lambdaQuery()
                .eq(CommunityLike::getUserId, userId)
                .eq(CommunityLike::getArticleId, articleId)) > 0;
    }

    private boolean isFavorited(Long userId, Long articleId) {
        return favoriteMapper.selectCount(Wrappers.<CommunityFavorite>lambdaQuery()
                .eq(CommunityFavorite::getUserId, userId)
                .eq(CommunityFavorite::getArticleId, articleId)) > 0;
    }

    private ReactionVO reaction(Long articleId, Long userId) {
        CommunityArticle article = requireArticle(articleId);
        ReactionVO vo = new ReactionVO();
        vo.setLiked(isLiked(userId, articleId));
        vo.setFavorited(isFavorited(userId, articleId));
        vo.setLikeCount(nvl(article.getLikeCount()));
        vo.setFavoriteCount(nvl(article.getFavoriteCount()));
        return vo;
    }

    private ArticleDetailVO buildDetail(CommunityArticle article, Long viewerId, boolean reviewer) {
        User author = userMapper.selectById(article.getUserId());
        ArticleDetailVO vo = new ArticleDetailVO();
        fillSummary(vo, article, author, isLiked(viewerId, article.getId()),
                isFavorited(viewerId, article.getId()));
        vo.setContent(article.getContent());
        vo.setPlanId(article.getPlanId());
        boolean owner = Objects.equals(article.getUserId(), viewerId);
        vo.setCanEdit(owner && (CommunityArticle.DRAFT.equals(article.getStatus())
                || CommunityArticle.REJECTED.equals(article.getStatus())));
        vo.setCanDelete(owner);
        // 作者兼审核员能看到自己的文章，但审核按钮不出现；后端 approve/reject/takedown 也会 403。
        vo.setCanModerate(reviewer && !owner);
        return vo;
    }

    private List<ArticleSummaryVO> mapSummaries(List<CommunityArticle> records, Long viewerId) {
        if (records == null || records.isEmpty()) {
            return List.of();
        }
        List<Long> articleIds = records.stream().map(CommunityArticle::getId).toList();
        Set<Long> authorIds = records.stream().map(CommunityArticle::getUserId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, User> authors = new HashMap<>();
        if (!authorIds.isEmpty()) {
            for (User u : userMapper.selectBatchIds(authorIds)) {
                authors.put(u.getId(), u);
            }
        }
        Set<Long> liked = viewerId == null ? Set.of() : likeMapper.selectList(
                        Wrappers.<CommunityLike>lambdaQuery()
                                .eq(CommunityLike::getUserId, viewerId)
                                .in(CommunityLike::getArticleId, articleIds)).stream()
                .map(CommunityLike::getArticleId).collect(Collectors.toCollection(HashSet::new));
        Set<Long> favorited = viewerId == null ? Set.of() : favoriteMapper.selectList(
                        Wrappers.<CommunityFavorite>lambdaQuery()
                                .eq(CommunityFavorite::getUserId, viewerId)
                                .in(CommunityFavorite::getArticleId, articleIds)).stream()
                .map(CommunityFavorite::getArticleId).collect(Collectors.toCollection(HashSet::new));
        List<ArticleSummaryVO> result = new ArrayList<>(records.size());
        for (CommunityArticle a : records) {
            ArticleSummaryVO vo = new ArticleSummaryVO();
            fillSummary(vo, a, authors.get(a.getUserId()), liked.contains(a.getId()), favorited.contains(a.getId()));
            result.add(vo);
        }
        return result;
    }

    private void fillSummary(ArticleSummaryVO vo, CommunityArticle a, User author, boolean liked, boolean favorited) {
        vo.setId(a.getId());
        vo.setAuthorId(a.getUserId());
        vo.setAuthorName(displayName(author));
        vo.setTitle(a.getTitle());
        vo.setSummary(a.getSummary());
        vo.setCategory(a.getCategory());
        vo.setDestination(a.getDestination());
        vo.setDays(a.getDays());
        vo.setTags(CommunityContent.splitTags(a.getTags()));
        vo.setAiGenerated(nvl(a.getAiGenerated()) == 1);
        vo.setStatus(a.getStatus());
        vo.setRejectReason(a.getRejectReason());
        vo.setLikeCount(nvl(a.getLikeCount()));
        vo.setFavoriteCount(nvl(a.getFavoriteCount()));
        vo.setCommentCount(nvl(a.getCommentCount()));
        vo.setViewCount(nvl(a.getViewCount()));
        vo.setLiked(liked);
        vo.setFavorited(favorited);
        vo.setPublishedAt(a.getPublishedAt());
        vo.setSubmittedAt(a.getSubmittedAt());
        vo.setCreatedAt(a.getCreateTime());
        vo.setUpdatedAt(a.getUpdateTime());
    }

    private List<CommunityCommentVO> mapComments(List<CommunityComment> comments) {
        if (comments == null || comments.isEmpty()) {
            return List.of();
        }
        Set<Long> userIds = comments.stream().map(CommunityComment::getUserId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, User> users = new HashMap<>();
        if (!userIds.isEmpty()) {
            for (User u : userMapper.selectBatchIds(userIds)) {
                users.put(u.getId(), u);
            }
        }
        List<CommunityCommentVO> result = new ArrayList<>(comments.size());
        for (CommunityComment c : comments) {
            CommunityCommentVO vo = new CommunityCommentVO();
            vo.setId(c.getId());
            vo.setArticleId(c.getArticleId());
            vo.setAuthorId(c.getUserId());
            vo.setAuthorName(displayName(users.get(c.getUserId())));
            vo.setContent(c.getContent());
            vo.setStatus(c.getStatus());
            vo.setRejectReason(c.getRejectReason());
            vo.setCreateTime(c.getCreateTime());
            result.add(vo);
        }
        return result;
    }

    private String articleScanText(CommunityArticle article) {
        return String.join("\n",
                article.getTitle() == null ? "" : article.getTitle(),
                article.getSummary() == null ? "" : article.getSummary(),
                article.getContent() == null ? "" : article.getContent(),
                article.getTags() == null ? "" : article.getTags());
    }

    /** 仅由审核员可见的列表/详情路径调用；公开列表、普通作者不填充辅助提示。 */
    private void attachScreeningHints(List<Long> articleIds, List<? extends ArticleSummaryVO> vos) {
        if (articleIds == null || articleIds.isEmpty() || vos == null || vos.isEmpty()) {
            return;
        }
        Map<Long, ModerationScan> scans = contentScreeningService.latestFor(
                ContentScreeningService.TARGET_ARTICLE, articleIds);
        if (scans.isEmpty()) {
            return;
        }
        for (ArticleSummaryVO vo : vos) {
            ModerationScan scan = scans.get(vo.getId());
            if (scan == null) {
                continue;
            }
            vo.setModerationRiskLevel(scan.getRiskLevel());
            vo.setModerationRuleVersion(scan.getRulesetVersion());
            vo.setModerationHits(contentScreeningService.toHitVOs(scan));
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

    private int nvl(Integer value) {
        return value == null ? 0 : value;
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private record Normalized(String title, String summary, String content, String category,
                              String destination, Integer days, String tags) {
    }
}
