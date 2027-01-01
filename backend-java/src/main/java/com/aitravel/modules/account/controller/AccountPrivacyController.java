package com.aitravel.modules.account.controller;

import com.aitravel.common.api.Result;
import com.aitravel.modules.account.dto.CancelDeletionRequest;
import com.aitravel.modules.account.dto.DeletionRequestVO;
import com.aitravel.modules.account.dto.ExportTicketVO;
import com.aitravel.modules.account.dto.PasswordRequest;
import com.aitravel.modules.account.service.AccountDeletionService;
import com.aitravel.modules.account.service.AccountExportService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/** 账号隐私接口（S4-1）：注销申请/撤回、数据导出/一次性下载、ADMIN 台账重放。 */
@RestController
@RequestMapping("/api/account")
@RequiredArgsConstructor
public class AccountPrivacyController {

    private final AccountDeletionService deletionService;
    private final AccountExportService exportService;

    @PostMapping("/deletion")
    public Result<DeletionRequestVO> requestDeletion(@Valid @RequestBody PasswordRequest req) {
        return Result.ok(deletionService.requestDeletion(req.getPassword()));
    }

    @PostMapping("/deletion/cancel")
    public Result<String> cancelDeletion(@Valid @RequestBody CancelDeletionRequest req) {
        return Result.ok(deletionService.cancelDeletion(req));
    }

    @PostMapping("/export")
    public Result<ExportTicketVO> export(@Valid @RequestBody PasswordRequest req) {
        return Result.ok(exportService.requestExport(req.getPassword()));
    }

    @GetMapping("/export/download")
    public ResponseEntity<byte[]> download(@RequestParam(value = "token", required = false) String token) {
        AccountExportService.ExportDownload download = exportService.download(token);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType("application/zip"));
        headers.setContentLength(download.content().length);
        headers.set(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                .filename(download.fileName(), StandardCharsets.UTF_8).build().toString());
        headers.setCacheControl("no-store");
        return ResponseEntity.ok().headers(headers).body(download.content());
    }

    @PostMapping("/admin/deletion/replay")
    public Result<Map<String, Object>> replay() {
        return Result.ok(deletionService.replayFromLedger());
    }
}
