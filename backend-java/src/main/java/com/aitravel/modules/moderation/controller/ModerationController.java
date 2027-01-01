package com.aitravel.modules.moderation.controller;

import com.aitravel.common.api.PageResult;
import com.aitravel.common.api.Result;
import com.aitravel.modules.moderation.dto.AppealCreateRequest;
import com.aitravel.modules.moderation.dto.CommunityAppealVO;
import com.aitravel.modules.moderation.dto.ModerationActionVO;
import com.aitravel.modules.moderation.dto.ReportCreateRequest;
import com.aitravel.modules.moderation.dto.ReportVO;
import com.aitravel.modules.moderation.service.ModerationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 社区举报与申诉接口（S2-3，用户侧）。全局 AuthInterceptor 保证登录；身份取 CurrentUser，不接受客户端 userId。
 */
@RestController
@RequestMapping("/api/community")
@RequiredArgsConstructor
public class ModerationController {

    private final ModerationService moderationService;

    @PostMapping("/reports")
    public Result<ReportVO> createReport(@Valid @RequestBody ReportCreateRequest req) {
        return Result.ok(moderationService.createReport(req));
    }

    @GetMapping("/me/reports")
    public Result<PageResult<ReportVO>> myReports(
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size,
            @RequestParam(required = false) String status) {
        return Result.ok(moderationService.myReports(page, size, status));
    }

    @GetMapping("/me/appeals/eligible")
    public Result<List<ModerationActionVO>> eligibleAppeals() {
        return Result.ok(moderationService.eligibleAppeals());
    }

    @PostMapping("/appeals")
    public Result<CommunityAppealVO> createAppeal(@Valid @RequestBody AppealCreateRequest req) {
        return Result.ok(moderationService.createAppeal(req));
    }

    @GetMapping("/me/appeals")
    public Result<PageResult<CommunityAppealVO>> myAppeals(
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size) {
        return Result.ok(moderationService.myAppeals(page, size));
    }
}
