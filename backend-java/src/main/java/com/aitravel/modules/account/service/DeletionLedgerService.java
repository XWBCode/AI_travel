package com.aitravel.modules.account.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 独立删除台账（S4-1）。
 *
 * <p>台账写在数据库之外的追加文件（路径由 app.privacy.ledger-file 配置），不随业务库备份恢复/回滚。
 * 追加失败抛异常，使调用方事务回滚；数据库恢复后按台账重放 DELETE_COMPLETE（见 AccountDeletionService#replayFromLedger）。
 */
@Slf4j
@Service
public class DeletionLedgerService {

    private final ObjectMapper objectMapper;
    private final Path ledgerPath;

    public DeletionLedgerService(ObjectMapper objectMapper,
                                 @Value("${app.privacy.ledger-file:../data/privacy-ledger.jsonl}") String ledgerFile) {
        this.objectMapper = objectMapper;
        this.ledgerPath = Path.of(ledgerFile).toAbsolutePath().normalize();
    }

    /** 追加一条台账事件；线程内串行，进程内同步；失败抛出 IllegalStateException。 */
    public synchronized void append(String event, Map<String, Object> fields) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("event", event);
        line.put("recordedAt", LocalDateTime.now().toString());
        if (fields != null) {
            line.putAll(fields);
        }
        try {
            Path parent = ledgerPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            String json = objectMapper.writeValueAsString(line);
            Files.writeString(ledgerPath, json + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            log.error("写独立删除台账失败 event={} path={} err={}", event, ledgerPath, e.getClass().getSimpleName());
            throw new IllegalStateException("deletion ledger write failed", e);
        }
    }

    /** 读取全部台账事件（只读；坏行跳过并警告，不影响合法记录）。 */
    public synchronized List<Map<String, Object>> readEntries() {
        if (!Files.exists(ledgerPath)) {
            return List.of();
        }
        List<Map<String, Object>> entries = new ArrayList<>();
        try {
            for (String line : Files.readAllLines(ledgerPath, StandardCharsets.UTF_8)) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    Map<String, Object> entry = objectMapper.readValue(line, new TypeReference<Map<String, Object>>() {
                    });
                    entries.add(entry);
                } catch (Exception e) {
                    log.warn("删除台账存在无法解析的行，已跳过 path={}", ledgerPath);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("deletion ledger read failed", e);
        }
        return entries;
    }

    public Path path() {
        return ledgerPath;
    }
}
