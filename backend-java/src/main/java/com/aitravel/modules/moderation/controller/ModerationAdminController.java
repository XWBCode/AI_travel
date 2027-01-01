package com.aitravel.modules.moderation.controller;

import com.aitravel.common.api.PageResult;
import com.aitravel.common.api.Result;
import com.aitravel.modules.moderation.dto.AppealAdminVO;
import com.aitravel.modules.moderation.dto.AppealReviewRequest;
import com.aitravel.modules.moderation.dto.CommentReviewRequest;
import com.aitravel.modules.moderation.dto.ModerationAuditVO;
import com.aitravel.modules.moderation.dto.PendingCommentVO;
import com.aitravel.modules.moderation.dto.ReportAdminVO;
import com.aitravel.modules.moderation.dto.ResolveReportRequest;
import com.aitravel.modules.moderation.service.CommentModerationService;
import com.aitravel.modules.moderation.service.ModerationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 举报/申诉处理台接口（S2-3，审核员与管理员）。角色、回避与状态校验全部在 Service 层强制。
 */
@RestController
@RequestMapping("/api/community/admin")
@RequiredArgsConstructor
public class ModerationAdminController {

    private final ModerationService moderationService;
    private final CommentModerationService commentModerationService;

    @GetMapping("/reports")
    public Result<PageResult<ReportAdminVO>> reports(
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size,
            @RequestParam(defaultValue = "PENDING") String status,
            @RequestParam(required = false) String targetType) {
        return Result.ok(moderationService.adminReports(page, size, status, targetType));
    }

    @PostMapping("/reports/{id}/resolve")
    public Result<ReportAdminVO> resolveReport(@PathVariable Long id,
                                               @Valid @RequestBody ResolveReportRequest req) {
        return Result.ok(moderationService.resolveReport(id, req));
    }

    @GetMapping("/appeals")
    public Result<PageResult<AppealAdminVO>> appeals(
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size,
            @RequestParam(defaultValue = "PENDING_REVIEW") String status) {
        return Result.ok(moderationService.adminAppeals(page, size, status));
    }

    @PostMapping("/appeals/{id}/review")
    public Result<AppealAdminVO> reviewAppeal(@PathVariable Long id,
                                              @Valid @RequestBody AppealReviewRequest req) {
        return Result.ok(moderationService.reviewAppeal(id, req));
    }

    // ---------------- 待审评论人工复核（S2-4） ----------------

    @GetMapping("/comments/pending")
    public Result<PageResult<PendingCommentVO>> pendingComments(
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size) {
        return Result.ok(commentModerationService.pendingComments(page, size));
    }

    @PostMapping("/comments/{id}/review")
    public Result<PendingCommentVO> reviewComment(@PathVariable Long id,
                                                  @Valid @RequestBody CommentReviewRequest req) {
        return Result.ok(commentModerationService.reviewComment(id, req));
    }

    @GetMapping("/moderation-audit")
    public Result<PageResult<ModerationAuditVO>> moderationAudit(
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String targetType) {
        return Result.ok(moderationService.moderationAudit(page, size, action, targetType));
    }
}
