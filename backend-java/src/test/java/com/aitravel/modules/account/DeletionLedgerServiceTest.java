package com.aitravel.modules.account;

import com.aitravel.modules.account.service.DeletionLedgerService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** S4-1 独立删除台账：追加、逐行 JSON、坏行跳过、缺失文件、写入失败与并发追加单测。 */
class DeletionLedgerServiceTest {

    @TempDir
    Path tempDir;

    private DeletionLedgerService service(Path path) {
        return new DeletionLedgerService(new ObjectMapper(), path.toString());
    }

    @Test
    @DisplayName("追加事件生成 UTF-8 JSONL，并可按顺序读回事件与字段")
    void appendAndReadRoundTrip() throws Exception {
        Path ledger = tempDir.resolve("nested/ledger.jsonl");
        DeletionLedgerService service = service(ledger);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("userId", 42L);
        fields.put("requestId", 99L);
        fields.put("note", "删除完成");
        service.append("DELETE_REQUEST", fields);
        service.append("DELETE_COMPLETE", Map.of("userId", 42L, "digest", "abc123"));

        List<Map<String, Object>> entries = service.readEntries();
        assertEquals(2, entries.size());
        assertEquals("DELETE_REQUEST", entries.get(0).get("event"));
        assertEquals("42", String.valueOf(entries.get(0).get("userId")));
        assertEquals("99", String.valueOf(entries.get(0).get("requestId")));
        assertEquals("删除完成", entries.get(0).get("note"));
        assertNotNull(entries.get(0).get("recordedAt"));
        assertEquals("DELETE_COMPLETE", entries.get(1).get("event"));
        assertEquals("abc123", entries.get(1).get("digest"));

        List<String> lines = Files.readAllLines(ledger, StandardCharsets.UTF_8);
        assertEquals(2, lines.size());
        assertTrue(lines.get(0).startsWith("{\"event\":\"DELETE_REQUEST\""));
        assertEquals(ledger.toAbsolutePath().normalize(), service.path());
    }

    @Test
    @DisplayName("坏行与空行被跳过，不影响合法台账记录")
    void corruptedLinesAreSkipped() throws Exception {
        Path ledger = tempDir.resolve("ledger.jsonl");
        Files.writeString(ledger, "{\"event\":\"DELETE_REQUEST\"}\n" +
                "not-json\n\n" + "{\"event\":\"DELETE_CANCEL\"}\n", StandardCharsets.UTF_8);

        List<Map<String, Object>> entries = service(ledger).readEntries();
        assertEquals(2, entries.size());
        assertEquals("DELETE_REQUEST", entries.get(0).get("event"));
        assertEquals("DELETE_CANCEL", entries.get(1).get("event"));
    }

    @Test
    @DisplayName("台账文件不存在时读取返回空列表")
    void missingFileReturnsEmpty() {
        assertTrue(service(tempDir.resolve("missing.jsonl")).readEntries().isEmpty());
    }

    @Test
    @DisplayName("追加写入失败抛 IllegalStateException，供业务事务回滚")
    void appendFailureThrows() throws Exception {
        Path asDirectory = tempDir.resolve("ledger-is-directory");
        Files.createDirectory(asDirectory);
        assertThrows(IllegalStateException.class,
                () -> service(asDirectory).append("DELETE_REQUEST", Map.of("userId", 1L)));
    }

    @Test
    @DisplayName("并发追加不相互覆盖、不产生坏行")
    void concurrentAppendKeepsAllEvents() throws Exception {
        Path ledger = tempDir.resolve("concurrent.jsonl");
        DeletionLedgerService service = service(ledger);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<Void>> tasks = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                final int id = i;
                tasks.add(() -> {
                    service.append("DELETE_REQUEST", Map.of("userId", id));
                    return null;
                });
            }
            for (Future<Void> future : pool.invokeAll(tasks)) {
                future.get();
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(20, Files.readAllLines(ledger, StandardCharsets.UTF_8).size());
        List<Map<String, Object>> entries = service.readEntries();
        assertEquals(20, entries.size());
        assertTrue(entries.stream().allMatch(e -> "DELETE_REQUEST".equals(e.get("event"))));
    }
}
