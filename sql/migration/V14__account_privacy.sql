-- ============================================================
-- V14 · M4-1 S4-1 账号注销、数据导出与删除重放
-- 依据：docs/design/19-M4-1-S4-1-账号注销数据导出与删除重放-设计.md
-- 回滚：sql/rollback/U14__account_privacy_rollback.sql（销毁注销/导出/隐私审计数据）
-- ============================================================

-- 1) 内容冷静期隐藏标记：公开列表/详情过滤；撤回时恢复；注销生效后物理删除
ALTER TABLE `t_community_article`
    ADD COLUMN `pending_deletion` TINYINT NOT NULL DEFAULT 0 COMMENT '1=账号注销冷静期中，公开不可见' AFTER `deleted`;

ALTER TABLE `t_community_comment`
    ADD COLUMN `pending_deletion` TINYINT NOT NULL DEFAULT 0 COMMENT '1=账号注销冷静期中，公开不可见' AFTER `deleted`;

-- 2) 注销申请：7 天冷静期；active_key 唯一保证同一用户仅一个 PENDING
CREATE TABLE IF NOT EXISTS `t_account_deletion_request`
(
    `id`                  BIGINT      NOT NULL COMMENT '主键（雪花 ID）',
    `user_id`             BIGINT      NOT NULL COMMENT '申请注销的用户',
    `status`              VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING / CANCELED / COMPLETED',
    `active_key`          VARCHAR(32)          DEFAULT NULL COMMENT 'PENDING 期间=user_id；终态 NULL',
    `requested_at`        DATETIME    NOT NULL COMMENT '申请时间',
    `execute_at`          DATETIME    NOT NULL COMMENT '冷静期结束/执行时间（申请+7天）',
    `canceled_at`         DATETIME             DEFAULT NULL COMMENT '撤回时间',
    `completed_at`        DATETIME             DEFAULT NULL COMMENT '删除完成时间',
    `retry_count`         INT         NOT NULL DEFAULT 0 COMMENT '清理尝试次数',
    `last_error`          VARCHAR(300)         DEFAULT NULL COMMENT '最近一次失败原因（不含个人信息）',
    `verification_digest` CHAR(64)             DEFAULT NULL COMMENT '删除完成验证摘要 SHA-256',
    `create_time`         DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time`         DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_account_deletion_active` (`active_key`),
    KEY `idx_account_deletion_due` (`status`, `execute_at`),
    KEY `idx_account_deletion_user` (`user_id`, `status`),
    CONSTRAINT `ck_account_deletion_status` CHECK (`status` IN ('PENDING', 'CANCELED', 'COMPLETED'))
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci COMMENT ='账号注销申请（7 天冷静期、可撤回、过期清理）';

-- 3) 导出请求：一次性 24h 下载链接（仅存 token 哈希）
CREATE TABLE IF NOT EXISTS `t_account_export_request`
(
    `id`          BIGINT       NOT NULL COMMENT '主键（雪花 ID）',
    `user_id`     BIGINT       NOT NULL COMMENT '导出人',
    `token_hash`  CHAR(64)     NOT NULL COMMENT '一次性下载 token 的 SHA-256',
    `file_path`   VARCHAR(512) NOT NULL COMMENT '服务端 ZIP 文件路径（不返回前端）',
    `file_size`   BIGINT       NOT NULL DEFAULT 0 COMMENT 'ZIP 字节数',
    `expires_at`  DATETIME     NOT NULL COMMENT '过期时间（创建后 24 小时）',
    `used_at`     DATETIME              DEFAULT NULL COMMENT '已下载时间；非空即作废',
    `create_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_account_export_token` (`token_hash`),
    KEY `idx_account_export_user` (`user_id`, `create_time`),
    KEY `idx_account_export_expires` (`expires_at`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci COMMENT ='数据导出请求（一次性下载链接，24h 有效）';

-- 4) 隐私审计（只追加；触发器阻止 UPDATE/DELETE）
CREATE TABLE IF NOT EXISTS `t_privacy_audit_log`
(
    `id`          BIGINT      NOT NULL COMMENT '主键（雪花 ID）',
    `user_id`     BIGINT      NOT NULL COMMENT '数据主体（被注销/导出/撤回的用户）',
    `actor_id`    BIGINT               DEFAULT NULL COMMENT '操作者（用户本人或系统 0）',
    `action`      VARCHAR(48) NOT NULL COMMENT 'DELETE_REQUEST/DELETE_CANCEL/DELETE_COMPLETE/DELETE_REPLAY/EXPORT_REQUEST/EXPORT_DOWNLOAD',
    `result`      VARCHAR(16) NOT NULL DEFAULT 'OK' COMMENT 'OK / FAIL',
    `detail`      VARCHAR(500)         DEFAULT NULL COMMENT '关联 ID/摘要/计数（不含密码/token/内容）',
    `trace_id`    VARCHAR(64)          DEFAULT NULL COMMENT '链路 traceId',
    `create_time` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    KEY `idx_privacy_audit_user` (`user_id`, `create_time`),
    KEY `idx_privacy_audit_time` (`create_time`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci COMMENT ='隐私请求只追加审计（注销/导出/重放）';

CREATE TRIGGER `trg_privacy_audit_no_update`
    BEFORE UPDATE
    ON `t_privacy_audit_log`
    FOR EACH ROW
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'privacy audit log is append-only: UPDATE denied';

CREATE TRIGGER `trg_privacy_audit_no_delete`
    BEFORE DELETE
    ON `t_privacy_audit_log`
    FOR EACH ROW
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'privacy audit log is append-only: DELETE denied';
