package com.aitravel.modules.governance.service;

import com.aitravel.modules.governance.entity.BootstrapAttempt;
import com.aitravel.modules.governance.mapper.BootstrapAttemptMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bootstrap 失败限流（DB 持久化、跨实例共享）。
 * 用户桶：10 分钟内 5 次失败 → 锁 15 分钟；IP 桶：10 分钟内 20 次 → 锁 15 分钟。
 * 只存计数和时间，不存任何凭据。
 */
@Service
@RequiredArgsConstructor
public class BootstrapAttemptService {

    private static final Duration WINDOW = Duration.ofMinutes(10);
    private static final Duration LOCK = Duration.ofMinutes(15);
    private static final int USER_LIMIT = 5;
    private static final int IP_LIMIT = 20;

    private final BootstrapAttemptMapper attemptMapper;
    private final AdminAuditService auditService;

    /** 只读检查；锁定期即使凭据正确也不放行。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public boolean isLocked(String username, String ip) {
        LocalDateTime now = LocalDateTime.now();
        for (String bucket : bucketKeys(username, ip)) {
            BootstrapAttempt attempt = attemptMapper.selectBucket(bucket);
            if (attempt != null && attempt.getLockedUntil() != null
                    && now.isBefore(attempt.getLockedUntil())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 记录一次失败，必须独立事务提交（外层认证失败抛异常不得回滚计数）。
     * 返回本次是否进入/处于锁定。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public LockOutcome recordFailure(String username, String ip, Long actorId) {
        LocalDateTime now = LocalDateTime.now();
        List<String> keys = new ArrayList<>(bucketKeys(username, ip));
        keys.sort(Comparator.naturalOrder());
        Map<String, BootstrapAttempt> locked = new LinkedHashMap<>();
        for (String key : keys) {
            attemptMapper.ensureBucket(key);
            locked.put(key, attemptMapper.lockBucket(key));
        }
        boolean userLocked = false;
        boolean ipLocked = false;
        boolean alreadyLocked = false;
        List<String> newlyLocked = new ArrayList<>();
        // 统一按 bucket 字典序加锁（上面已排序并全部锁住）后再更新，避免用户/IP 交叉死锁
        for (String key : keys) {
            BootstrapAttempt attempt = locked.get(key);
            if (attempt.getLockedUntil() != null && now.isBefore(attempt.getLockedUntil())) {
                alreadyLocked = true;
                if (key.startsWith("u:")) {
                    userLocked = true;
                } else {
                    ipLocked = true;
                }
                continue;
            }
            if (attempt.getWindowStart() == null || now.isAfter(attempt.getWindowStart().plus(WINDOW))) {
                attempt.setWindowStart(now);
                attempt.setFailCount(0);
                attempt.setLockedUntil(null);
            }
            int count = (attempt.getFailCount() == null ? 0 : attempt.getFailCount()) + 1;
            attempt.setFailCount(count);
            int limit = key.startsWith("u:") ? USER_LIMIT : IP_LIMIT;
            if (count >= limit) {
                attempt.setLockedUntil(now.plus(LOCK));
                newlyLocked.add(key.startsWith("u:") ? "用户" : "IP");
                if (key.startsWith("u:")) {
                    userLocked = true;
                } else {
                    ipLocked = true;
                }
            }
            attemptMapper.updateBucket(attempt);
        }
        if (!newlyLocked.isEmpty()) {
            auditService.append(new AdminAuditService.AuditEntry(
                    actorId, null, actorId, "BOOTSTRAP_LOCKOUT", null, "LOCKED",
                    "bootstrap 失败尝试达到阈值（" + String.join("、", newlyLocked)
                            + "桶），锁定 15 分钟", null));
        }
        return new LockOutcome(alreadyLocked || userLocked || ipLocked, userLocked, ipLocked);
    }

    /** 成功初始化后重置当前用户名计数（加入外层成功事务；失败回滚时一起回滚）。 */
    @Transactional(propagation = Propagation.REQUIRED, rollbackFor = Exception.class)
    public void resetUserOnSuccess(String username) {
        String key = userKey(username);
        attemptMapper.ensureBucket(key);
        BootstrapAttempt attempt = attemptMapper.lockBucket(key);
        if (attempt != null) {
            attempt.setWindowStart(LocalDateTime.now());
            attempt.setFailCount(0);
            attempt.setLockedUntil(null);
            attemptMapper.updateBucket(attempt);
        }
    }

    public List<String> bucketKeys(String username, String ip) {
        List<String> keys = new ArrayList<>(2);
        keys.add(userKey(username));
        keys.add(ipKey(ip));
        return keys;
    }

    private String userKey(String username) {
        return "u:" + (username == null ? "unknown" : username);
    }

    private String ipKey(String ip) {
        return "ip:" + (ip == null || ip.isBlank() ? "unknown" : ip);
    }

    public record LockOutcome(boolean locked, boolean userLocked, boolean ipLocked) {
    }
}
