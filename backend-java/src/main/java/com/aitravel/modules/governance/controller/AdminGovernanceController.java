package com.aitravel.modules.governance.controller;

import com.aitravel.common.api.PageResult;
import com.aitravel.common.api.Result;
import com.aitravel.modules.governance.dto.AcceptInviteRequest;
import com.aitravel.modules.governance.dto.AdminAuditLogVO;
import com.aitravel.modules.governance.dto.AuditVerifyVO;
import com.aitravel.modules.governance.dto.BootstrapRequest;
import com.aitravel.modules.governance.dto.BootstrapStatusVO;
import com.aitravel.modules.governance.dto.RoleChangeRequest;
import com.aitravel.modules.governance.dto.RoleChangeVO;
import com.aitravel.modules.governance.dto.RoleReviewRequest;
import com.aitravel.modules.governance.service.AdminAuditService;
import com.aitravel.modules.governance.service.AdminBootstrapService;
import com.aitravel.modules.governance.service.AdminGovernanceService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员治理接口（S2-2）。所有接口要求登录（全局 AuthInterceptor，每请求查库角色）；
 * bootstrap-status 例外对任意登录用户可用，其余在 Service 层强制 ADMIN（bootstrap 需配置账号+凭据+密码）。
 */
@RestController
@RequestMapping("/api/community/admin")
@RequiredArgsConstructor
public class AdminGovernanceController {

    private final AdminBootstrapService bootstrapService;
    private final AdminGovernanceService governanceService;
    private final AdminAuditService auditService;

    // ---------------- 部署期双人初始化 ----------------

    @GetMapping("/bootstrap-status")
    public Result<BootstrapStatusVO> bootstrapStatus() {
        return Result.ok(bootstrapService.status());
    }

    @PostMapping("/bootstrap/primary")
    public Result<BootstrapStatusVO> bootstrapPrimary(
            @Valid @RequestBody BootstrapRequest req,
            @RequestHeader(value = "X-Bootstrap-Token", required = false) String token,
            HttpServletRequest httpRequest) {
        return Result.ok(bootstrapService.bootstrapPrimary(req.getPassword(), token,
                httpRequest.getRemoteAddr()));
    }

    @PostMapping("/bootstrap/secondary")
    public Result<BootstrapStatusVO> bootstrapSecondary(
            @Valid @RequestBody BootstrapRequest req,
            @RequestHeader(value = "X-Bootstrap-Token", required = false) String token,
            HttpServletRequest httpRequest) {
        return Result.ok(bootstrapService.bootstrapSecondary(req.getPassword(), token,
                httpRequest.getRemoteAddr()));
    }

    // ---------------- 角色申请 / 双人复核 / 邀请接受 ----------------

    @PostMapping("/role-requests")
    public Result<RoleChangeVO> create(@Valid @RequestBody RoleChangeRequest req) {
        return Result.ok(governanceService.create(req));
    }

    @GetMapping("/role-requests")
    public Result<PageResult<RoleChangeVO>> list(
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size,
            @RequestParam(required = false) String status) {
        return Result.ok(governanceService.list(page, size, status));
    }

    @PostMapping("/role-requests/{id}/review")
    public Result<RoleChangeVO> review(@PathVariable Long id,
                                       @Valid @RequestBody RoleReviewRequest req) {
        return Result.ok(governanceService.review(id, req));
    }

    @PostMapping("/role-requests/accept")
    public Result<RoleChangeVO> accept(@Valid @RequestBody AcceptInviteRequest req) {
        return Result.ok(governanceService.accept(req));
    }

    // ---------------- 不可变审计 ----------------

    @GetMapping("/audit")
    public Result<PageResult<AdminAuditLogVO>> audit(
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size) {
        return Result.ok(auditService.page(page, size));
    }

    @GetMapping("/audit/verify")
    public Result<AuditVerifyVO> verify(
            @RequestParam(required = false) String expectedHeadHash) {
        return Result.ok(auditService.verify(expectedHeadHash));
    }
}
