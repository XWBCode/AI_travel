package com.aitravel.modules.community.controller;

import com.aitravel.common.api.PageResult;
import com.aitravel.common.api.Result;
import com.aitravel.common.web.CurrentUser;
import com.aitravel.modules.community.dto.ArticleDetailVO;
import com.aitravel.modules.community.dto.ArticleRequest;
import com.aitravel.modules.community.dto.ArticleSummaryVO;
import com.aitravel.modules.community.dto.CommentRequest;
import com.aitravel.modules.community.dto.CommunityCommentVO;
import com.aitravel.modules.community.dto.ReactionVO;
import com.aitravel.modules.community.dto.ReasonRequest;
import com.aitravel.modules.community.service.CommunityService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 旅行社区接口（设计见 docs/design/13-社区模块-设计.md）。
 *
 * <p>所有接口均要求登录（由全局 AuthInterceptor 保证）；权限、归属与审核角色在 Service 层复核。
 * 公开列表只返回 PUBLISHED；每用户写入都从 CurrentUser 取身份，不接收客户端 userId。
 */
@RestController
@RequestMapping("/api/community")
@RequiredArgsConstructor
public class CommunityController {

    private final CommunityService communityService;

    // ---------------- 公开阅读 ----------------

    @GetMapping("/articles")
    public Result<PageResult<ArticleSummaryVO>> list(
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "12") long size,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "latest") String sort) {
        return Result.ok(communityService.listPublished(CurrentUser.requireUserId(), page, size,
                category, keyword, sort));
    }

    @GetMapping("/articles/{id}")
    public Result<ArticleDetailVO> detail(@PathVariable Long id) {
        return Result.ok(communityService.detail(id, CurrentUser.requireUserId()));
    }

    // ---------------- 作者写作 ----------------

    @PostMapping("/articles")
    public Result<ArticleDetailVO> create(@Valid @RequestBody ArticleRequest req) {
        return Result.ok(communityService.createArticle(CurrentUser.requireUserId(), req));
    }

    @PutMapping("/articles/{id}")
    public Result<ArticleDetailVO> update(@PathVariable Long id, @Valid @RequestBody ArticleRequest req) {
        return Result.ok(communityService.updateArticle(CurrentUser.requireUserId(), id, req));
    }

    @PostMapping("/articles/{id}/submit")
    public Result<ArticleDetailVO> submit(@PathVariable Long id) {
        return Result.ok(communityService.submitArticle(CurrentUser.requireUserId(), id));
    }

    @DeleteMapping("/articles/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        communityService.deleteArticle(CurrentUser.requireUserId(), id);
        return Result.ok();
    }

    @PostMapping("/articles/from-plan/{planId}")
    public Result<ArticleDetailVO> fromPlan(@PathVariable Long planId) {
        return Result.ok(communityService.createFromPlan(CurrentUser.requireUserId(), planId));
    }

    @GetMapping("/me/articles")
    public Result<PageResult<ArticleSummaryVO>> mine(
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "12") long size,
            @RequestParam(required = false) String status) {
        return Result.ok(communityService.listMine(CurrentUser.requireUserId(), page, size, status));
    }

    @GetMapping("/me/favorites")
    public Result<PageResult<ArticleSummaryVO>> favorites(
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "12") long size) {
        return Result.ok(communityService.listFavorites(CurrentUser.requireUserId(), page, size));
    }

    // ---------------- 互动 ----------------

    @PostMapping("/articles/{id}/like")
    public Result<ReactionVO> like(@PathVariable Long id) {
        return Result.ok(communityService.like(CurrentUser.requireUserId(), id));
    }

    @DeleteMapping("/articles/{id}/like")
    public Result<ReactionVO> unlike(@PathVariable Long id) {
        return Result.ok(communityService.unlike(CurrentUser.requireUserId(), id));
    }

    @PostMapping("/articles/{id}/favorite")
    public Result<ReactionVO> favorite(@PathVariable Long id) {
        return Result.ok(communityService.favorite(CurrentUser.requireUserId(), id));
    }

    @DeleteMapping("/articles/{id}/favorite")
    public Result<ReactionVO> unfavorite(@PathVariable Long id) {
        return Result.ok(communityService.unfavorite(CurrentUser.requireUserId(), id));
    }

    @GetMapping("/articles/{id}/comments")
    public Result<PageResult<CommunityCommentVO>> comments(
            @PathVariable Long id,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size) {
        return Result.ok(communityService.listComments(id, CurrentUser.requireUserId(), page, size));
    }

    @PostMapping("/articles/{id}/comments")
    public Result<CommunityCommentVO> addComment(@PathVariable Long id,
                                                 @Valid @RequestBody CommentRequest req) {
        return Result.ok(communityService.addComment(CurrentUser.requireUserId(), id, req));
    }

    @DeleteMapping("/comments/{commentId}")
    public Result<Void> deleteComment(@PathVariable Long commentId) {
        communityService.deleteComment(CurrentUser.requireUserId(), commentId);
        return Result.ok();
    }

    // ---------------- 管理员审核 ----------------

    @GetMapping("/admin/articles")
    public Result<PageResult<ArticleSummaryVO>> adminList(
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size,
            @RequestParam(defaultValue = "PENDING") String status) {
        return Result.ok(communityService.adminList(CurrentUser.requireUserId(), page, size, status));
    }

    @PostMapping("/admin/articles/{id}/approve")
    public Result<Void> approve(@PathVariable Long id) {
        communityService.approve(CurrentUser.requireUserId(), id);
        return Result.ok();
    }

    @PostMapping("/admin/articles/{id}/reject")
    public Result<Void> reject(@PathVariable Long id, @Valid @RequestBody ReasonRequest req) {
        communityService.reject(CurrentUser.requireUserId(), id, req.getReason());
        return Result.ok();
    }

    @PostMapping("/admin/articles/{id}/takedown")
    public Result<Void> takedown(@PathVariable Long id,
                                 @RequestBody(required = false) ReasonRequest req) {
        communityService.takedown(CurrentUser.requireUserId(), id, req == null ? null : req.getReason());
        return Result.ok();
    }
}
