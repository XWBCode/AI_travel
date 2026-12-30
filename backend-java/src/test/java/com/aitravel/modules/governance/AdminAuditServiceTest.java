package com.aitravel.modules.governance;

import com.aitravel.common.web.CurrentUser;
import com.aitravel.modules.governance.dto.AuditVerifyVO;
import com.aitravel.modules.governance.entity.AdminAuditHead;
import com.aitravel.modules.governance.entity.AdminAuditLog;
import com.aitravel.modules.governance.mapper.AdminAuditHeadMapper;
import com.aitravel.modules.governance.mapper.AdminAuditLogMapper;
import com.aitravel.modules.governance.service.AdminAuditService;
import com.aitravel.modules.user.entity.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * S2-2 审计：规范化/哈希固定向量、seq 显式分配并纳入哈希、全表 verify 识别链/缺失/尾截断/锚点。
 */
@ExtendWith(MockitoExtension.class)
class AdminAuditServiceTest {

    @Mock
    private AdminAuditLogMapper logMapper;
    @Mock
    private AdminAuditHeadMapper headMapper;
    @InjectMocks
    private AdminAuditService service;

    @BeforeEach
    void bindAdmin() {
        User admin = new User();
        admin.setId(1L);
        admin.setUsername("admin");
        admin.setRole("ADMIN");
        admin.setStatus(0);
        admin.setTokenVersion(0);
        CurrentUser.bind(null, admin);
    }

    @AfterEach
    void tearDown() {
        CurrentUser.unbind();
    }

    @Test
    @DisplayName("规范化固定向量：NFC、CRLF→LF、Unicode/emoji、固定 JSON 字段顺序、seq 参与哈希")
    void canonicalVectorIsStable() {
        AdminAuditLog log = new AdminAuditLog();
        log.setSeq(42L);
        log.setPrevHash("a".repeat(64));
        log.setEventId("123e4567-e89b-12d3-a456-426614174000");
        log.setEventTimeUtc(LocalDateTime.of(2026, 12, 30, 9, 15, 0, 123_000_000));
        log.setActorId(123L);
        log.setReviewerId(null);
        log.setTargetUserId(456L);
        log.setAction("role_change_review");
        log.setRole("admin");
        log.setResult("approved");
        // 输入特意用分解形式 e + combining acute 与 CRLF，规范化后应为 NFC 的 é 与 LF
        log.setDetail("中文🙂 cafe\u0301\r\n第二行");
        log.setTraceId("trace-1");

        String canonical = service.canonicalJson(log);
        String expected = "{\"seq\":42,\"prev_hash\":\"" + "a".repeat(64)
                + "\",\"event_id\":\"123e4567-e89b-12d3-a456-426614174000\","
                + "\"event_time_utc\":\"2026-12-30T09:15:00.123Z\",\"actor_id\":\"123\","
                + "\"reviewer_id\":null,\"target_user_id\":\"456\","
                + "\"action\":\"ROLE_CHANGE_REVIEW\",\"role\":\"ADMIN\",\"result\":\"APPROVED\","
                + "\"detail\":\"中文🙂 café\\n第二行\",\"trace_id\":\"trace-1\"}";
        assertEquals(expected, canonical);
        // 由 Python json.dumps(ensure_ascii=False,separators=(',',':')) + SHA-256 独立算出的向量
        assertEquals("1f47a6e6d8ec9545d4ebf2de85920fb0ecc867a9fdd61f1ddf633582ed16d40a",
                service.computeHash(log));
    }

    @Test
    @DisplayName("append 在链头锁下取 last_seq+1，写入 prev_hash 并同步 head；seq 进入 hash")
    void appendAllocatesNextSeqUnderHead() {
        AdminAuditHead head = head(5, "b".repeat(64), 5);
        when(headMapper.lockHead()).thenReturn(head);
        when(logMapper.insertLog(any())).thenReturn(1);
        when(headMapper.updateHead(anyLong(), anyString(), anyLong())).thenReturn(1);

        AdminAuditLog written = service.append(new AdminAuditService.AuditEntry(
                7L, null, 8L, "ROLE_CHANGE_CREATE", "ADMIN", "PENDING", "原因", "trace-x"));

        ArgumentCaptor<AdminAuditLog> captor = ArgumentCaptor.forClass(AdminAuditLog.class);
        verify(logMapper).insertLog(captor.capture());
        AdminAuditLog stored = captor.getValue();
        assertEquals(6L, stored.getSeq());
        assertEquals("b".repeat(64), stored.getPrevHash());
        assertNotNull(stored.getEventId());
        assertEquals(service.computeHash(stored), stored.getHash());
        assertEquals(stored.getHash(), written.getHash());
        verify(headMapper).updateHead(eq(6L), eq(stored.getHash()), eq(6L));
    }

    @Test
    @DisplayName("verify 干净链通过，记录头与扫描结果一致")
    void verifyCleanChain() {
        AdminAuditLog l1 = log(1L, AdminAuditService.ZERO_HASH, "首个事件");
        AdminAuditLog l2 = log(2L, l1.getHash(), "第二个事件");
        when(headMapper.selectHead()).thenReturn(head(2, l2.getHash(), 2));
        when(logMapper.selectAllAsc()).thenReturn(List.of(l1, l2));

        AuditVerifyVO vo = service.verify(null);

        assertTrue(vo.isOk());
        assertEquals(2, vo.getCount());
        assertEquals(2, vo.getLastSeq());
        assertEquals(l2.getHash(), vo.getComputedHeadHash());
        assertEquals(l2.getHash(), vo.getRecordedHead().getLastHash());
        assertTrue(vo.getFailures().isEmpty());
    }

    @Test
    @DisplayName("verify 发现内容篡改、断链、尾截断、链头不一致与外部锚点不一致")
    void verifyDetectsTamperTailAndHeadMismatch() {
        AdminAuditLog l1 = log(1L, AdminAuditService.ZERO_HASH, "原事件1");
        AdminAuditLog l2 = log(2L, l1.getHash(), "原事件2");
        AdminAuditLog l3 = log(3L, l2.getHash(), "原事件3");
        // 篡改 seq=2 的 detail，不更新 hash；下一条 prev 仍指向原 hash2
        l2.setDetail("被篡改");
        when(headMapper.selectHead()).thenReturn(head(4, "c".repeat(64), 4));
        when(logMapper.selectAllAsc()).thenReturn(List.of(l1, l2, l3));

        AuditVerifyVO vo = service.verify("f".repeat(64));

        assertFalse(vo.isOk());
        Set<String> types = vo.getFailures().stream().map(AuditVerifyVO.Failure::getType)
                .collect(Collectors.toSet());
        assertTrue(types.contains("HASH_MISMATCH"), types.toString());
        assertTrue(types.contains("CHAIN_BROKEN"), types.toString());
        assertTrue(types.contains("TAIL_TRUNCATED"), types.toString());
        assertTrue(types.contains("HEAD_MISMATCH"), types.toString());
        assertTrue(types.contains("RECORD_COUNT_MISMATCH"), types.toString());
        assertTrue(types.contains("HEAD_HASH_MISMATCH"), types.toString());
        assertTrue(types.contains("EXTERNAL_ANCHOR_MISMATCH"), types.toString());
    }

    @Test
    @DisplayName("verify 发现 seq 空洞（记录缺失），即使链式 prev/hash 重算连续")
    void verifyDetectsMissingRecord() {
        AdminAuditLog l1 = log(1L, AdminAuditService.ZERO_HASH, "事件1");
        AdminAuditLog l3 = log(3L, l1.getHash(), "事件3");
        when(headMapper.selectHead()).thenReturn(head(3, l3.getHash(), 2));
        when(logMapper.selectAllAsc()).thenReturn(List.of(l1, l3));

        AuditVerifyVO vo = service.verify(null);

        assertFalse(vo.isOk());
        assertTrue(vo.getFailures().stream().anyMatch(f -> "MISSING_RECORD".equals(f.getType())),
                vo.getFailures().toString());
    }

    private AdminAuditLog log(long seq, String prevHash, String detail) {
        AdminAuditLog log = new AdminAuditLog();
        log.setSeq(seq);
        log.setPrevHash(prevHash);
        log.setEventId(String.format("00000000-0000-0000-0000-%012d", seq));
        log.setEventTimeUtc(LocalDateTime.of(2026, 12, 30, 9, 15, 0).plusNanos(seq * 1_000_000));
        log.setActorId(1L);
        log.setTargetUserId(2L);
        log.setAction("ROLE_CHANGE_CREATE");
        log.setRole("ADMIN");
        log.setResult("PENDING");
        log.setDetail(detail);
        log.setHash(service.computeHash(log));
        return log;
    }

    private AdminAuditHead head(long lastSeq, String lastHash, long count) {
        AdminAuditHead head = new AdminAuditHead();
        head.setId(1);
        head.setLastSeq(lastSeq);
        head.setLastHash(lastHash);
        head.setRecordCount(count);
        return head;
    }
}
