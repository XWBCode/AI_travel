-- ============================================================
-- V10 · M4-1 S2-2 管理员开通、双人复核、撤权与不可变审计
-- 依据：docs/design/15-M4-1-S2-2-管理员开通与审计-设计.md（v3，PM 已批准编码）
-- 回滚：sql/rollback/U10__community_admin_governance_rollback.sql（会删除治理与审计数据）
-- ============================================================

-- 1) 每个用户独立的凭证版本：撤权时 +1，旧 JWT 下一次请求即失效
ALTER TABLE `t_user`
    ADD COLUMN `token_version` INT NOT NULL DEFAULT 0 COMMENT '凭证版本；撤权时+1使旧JWT立即失效',
    MODIFY COLUMN `role` VARCHAR(32) NOT NULL DEFAULT 'USER' COMMENT '角色：USER/COMMUNITY_MODERATOR/ADMIN';

-- 2) 部署期双人初始化仪式状态（单行 id=1）
CREATE TABLE IF NOT EXISTS `t_community_admin_state`
(
    `id`                  TINYINT     NOT NULL,
    `phase`               VARCHAR(16) NOT NULL COMMENT 'INITIAL / PRIMARY_DONE / CLOSED',
    `primary_admin_id`    BIGINT               DEFAULT NULL,
    `secondary_admin_id`  BIGINT               DEFAULT NULL,
    `closed_at`           DATETIME             DEFAULT NULL,
    `create_time`         DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time`         DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    CONSTRAINT `ck_community_admin_state_phase` CHECK (`phase` IN ('INITIAL', 'PRIMARY_DONE', 'CLOSED'))
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci COMMENT ='管理员初始化仪式状态（单行；不保存任何初始化凭据）';

-- V10 迁移时按真实未删除 ADMIN 数一次性回填：
-- 0 个 -> INITIAL；1 个 -> PRIMARY_DONE（primary_admin_id=该 ADMIN）；>=2 个 -> CLOSED。
-- 迁移完成后即使以后没有 ADMIN，也不会重开初始化入口（本行不随 t_user 重算）。
INSERT INTO `t_community_admin_state` (`id`, `phase`, `primary_admin_id`, `closed_at`)
SELECT 1,
       CASE WHEN c.admin_count = 0 THEN 'INITIAL'
            WHEN c.admin_count = 1 THEN 'PRIMARY_DONE'
            ELSE 'CLOSED' END,
       CASE WHEN c.admin_count = 1 THEN c.only_admin_id ELSE NULL END,
       CASE WHEN c.admin_count >= 2 THEN NOW() ELSE NULL END
FROM (SELECT COUNT(*) AS admin_count, MIN(`id`) AS only_admin_id
      FROM `t_user`
      WHERE `deleted` = 0
        AND UPPER(`role`) = 'ADMIN') c
ON DUPLICATE KEY UPDATE `id` = `id`;

-- 3) Bootstrap 失败尝试限流桶（用户/IP；不保存 token/密码/凭据哈希）
CREATE TABLE IF NOT EXISTS `t_bootstrap_attempt`
(
    `bucket`       VARCHAR(128) NOT NULL COMMENT 'u:<username> 或 ip:<client_ip>',
    `window_start` DATETIME     NOT NULL,
    `fail_count`   INT          NOT NULL DEFAULT 0,
    `locked_until` DATETIME              DEFAULT NULL,
    `updated_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`bucket`),
    KEY `idx_bootstrap_attempt_updated` (`updated_at`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci COMMENT ='Bootstrap 失败限流（10分钟窗口，锁15分钟；跨实例共享）';

-- 4) 角色申请（GRANT/REVOKE）；active_key 唯一键保证同一目标同一时刻仅一条活跃申请
CREATE TABLE IF NOT EXISTS `t_admin_role_change`
(
    `id`              BIGINT       NOT NULL COMMENT '主键（雪花 ID）',
    `action`          VARCHAR(16)  NOT NULL COMMENT 'GRANT / REVOKE',
    `role`            VARCHAR(32)           DEFAULT NULL COMMENT 'GRANT 目标角色；REVOKE 申请时目标角色快照',
    `target_user_id`  BIGINT       NOT NULL,
    `initiator_id`    BIGINT       NOT NULL,
    `reviewer_id`     BIGINT                DEFAULT NULL,
    `status`          VARCHAR(24)  NOT NULL COMMENT 'PENDING_REVIEW / APPROVED / COMPLETED / REJECTED / EXPIRED',
    `token_hash`      CHAR(64)              DEFAULT NULL COMMENT 'GRANT 一次性邀请码 SHA-256（不存明文）',
    `active_key`      VARCHAR(32)           DEFAULT NULL COMMENT '活跃期间=target_user_id；终态置 NULL',
    `expires_at`      DATETIME     NOT NULL,
    `review_reason`   VARCHAR(300)          DEFAULT NULL,
    `decided_at`      DATETIME              DEFAULT NULL,
    `completed_at`    DATETIME              DEFAULT NULL,
    `create_time`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_admin_role_change_active` (`active_key`),
    UNIQUE KEY `uk_admin_role_change_token_hash` (`token_hash`),
    KEY `idx_admin_role_change_target` (`target_user_id`, `status`),
    KEY `idx_admin_role_change_status` (`status`, `expires_at`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci COMMENT ='管理员角色申请：双人复核、邀请码哈希、单活跃申请';

-- 5) 不可变审计日志 + 链头。seq 由应用在链头行锁下分配（非 AUTO_INCREMENT）
CREATE TABLE IF NOT EXISTS `t_admin_audit_log`
(
    `seq`             BIGINT       NOT NULL,
    `event_id`        CHAR(36)     NOT NULL,
    `event_time_utc`  DATETIME(3)  NOT NULL COMMENT 'UTC 墙钟（展示层转 Asia/Shanghai）',
    `actor_id`        BIGINT       NOT NULL,
    `reviewer_id`     BIGINT                DEFAULT NULL,
    `target_user_id`  BIGINT                DEFAULT NULL,
    `action`          VARCHAR(48)  NOT NULL,
    `role`            VARCHAR(32)           DEFAULT NULL,
    `result`          VARCHAR(24)  NOT NULL,
    `detail`          VARCHAR(500)          DEFAULT NULL,
    `trace_id`        VARCHAR(64)           DEFAULT NULL,
    `prev_hash`       CHAR(64)     NOT NULL,
    `hash`            CHAR(64)     NOT NULL,
    PRIMARY KEY (`seq`),
    UNIQUE KEY `uk_admin_audit_event_id` (`event_id`),
    KEY `idx_admin_audit_event_time` (`event_time_utc`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci COMMENT ='管理员治理不可变审计（哈希链，seq 纳入哈希）';

CREATE TABLE IF NOT EXISTS `t_admin_audit_head`
(
    `id`            TINYINT   NOT NULL,
    `last_seq`      BIGINT    NOT NULL DEFAULT 0,
    `last_hash`     CHAR(64)  NOT NULL,
    `record_count`  BIGINT    NOT NULL DEFAULT 0,
    `updated_at`    DATETIME  NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci COMMENT ='管理员审计哈希链头（单行 id=1）';

INSERT INTO `t_admin_audit_head` (`id`, `last_seq`, `last_hash`, `record_count`)
VALUES (1, 0, '0000000000000000000000000000000000000000000000000000000000000000', 0);

-- 6) 数据库层防误改/误删（不能防拥有 DDL 权限的超级管理员；生产仍需权限收紧 + 外部锚定）
CREATE TRIGGER `trg_admin_audit_no_update`
    BEFORE UPDATE
    ON `t_admin_audit_log`
    FOR EACH ROW
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'admin audit log is append-only: UPDATE denied';

CREATE TRIGGER `trg_admin_audit_no_delete`
    BEFORE DELETE
    ON `t_admin_audit_log`
    FOR EACH ROW
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'admin audit log is append-only: DELETE denied';
