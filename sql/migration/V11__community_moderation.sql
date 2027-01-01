-- ============================================================
-- V11 · M4-1 S2-3 社区举报、申诉与审核记录
-- 依据：docs/design/16-M4-1-S2-3-社区举报申诉与处理台-设计.md
-- 回滚：sql/rollback/U11__community_moderation_rollback.sql（会删除举报/申诉/处置/审核记录数据）
-- ============================================================

-- 1) 举报：同人同对象待处理期间仅一条（active_key 唯一）；终态释放。
CREATE TABLE IF NOT EXISTS `t_community_report`
(
    `id`              BIGINT      NOT NULL COMMENT '主键（雪花 ID）',
    `reporter_id`     BIGINT      NOT NULL COMMENT '举报人；任何对外 VO 不返回',
    `target_type`     VARCHAR(16) NOT NULL COMMENT 'ARTICLE / COMMENT',
    `target_id`       BIGINT      NOT NULL COMMENT '被举报对象 ID',
    `article_id`      BIGINT      NOT NULL COMMENT '所属文章 ID（文章举报=自身）',
    `target_user_id`  BIGINT      NOT NULL COMMENT '举报时目标内容作者',
    `reason_code`     VARCHAR(32) NOT NULL COMMENT '举报类型代码（服务端白名单）',
    `detail`          VARCHAR(500) NOT NULL DEFAULT '' COMMENT '补充说明；OTHER 必填',
    `risk_level`      VARCHAR(8)  NOT NULL COMMENT 'HIGH / MEDIUM / LOW（服务端映射）',
    `status`          VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING / RESOLVED / DISMISSED',
    `decision`        VARCHAR(24)          DEFAULT NULL COMMENT 'DISMISS / REMOVE_COMMENT / TAKEDOWN_ARTICLE',
    `resolution`      VARCHAR(300)         DEFAULT NULL COMMENT '处理说明（对举报人展示）',
    `active_key`      VARCHAR(96)          DEFAULT NULL COMMENT '待处理期间 reporterId:targetType:targetId；终态 NULL',
    `handled_by`      BIGINT               DEFAULT NULL COMMENT '处理人',
    `handled_at`      DATETIME             DEFAULT NULL COMMENT '处理时间',
    `create_time`     DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time`     DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_community_report_active` (`active_key`),
    KEY `idx_community_report_queue` (`status`, `risk_level`, `create_time`),
    KEY `idx_community_report_target` (`target_type`, `target_id`, `status`),
    KEY `idx_community_report_reporter` (`reporter_id`, `create_time`),
    CONSTRAINT `ck_community_report_target` CHECK (`target_type` IN ('ARTICLE', 'COMMENT')),
    CONSTRAINT `ck_community_report_risk` CHECK (`risk_level` IN ('HIGH', 'MEDIUM', 'LOW')),
    CONSTRAINT `ck_community_report_status` CHECK (`status` IN ('PENDING', 'RESOLVED', 'DISMISSED')),
    CONSTRAINT `ck_community_report_decision` CHECK (`decision` IS NULL OR `decision` IN ('DISMISS', 'REMOVE_COMMENT', 'TAKEDOWN_ARTICLE'))
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci COMMENT ='社区举报：待处理唯一、风险排序、终态释放 active_key';

-- 2) 处置记录（申诉标的）：文章下架 / 评论被他人移除；自删不生成。
CREATE TABLE IF NOT EXISTS `t_moderation_action`
(
    `id`               BIGINT      NOT NULL COMMENT '主键（雪花 ID）',
    `action_type`      VARCHAR(32) NOT NULL COMMENT 'ARTICLE_TAKEDOWN / COMMENT_REMOVE',
    `target_type`      VARCHAR(16) NOT NULL COMMENT 'ARTICLE / COMMENT',
    `target_id`        BIGINT      NOT NULL COMMENT '目标 ID',
    `article_id`       BIGINT               DEFAULT NULL COMMENT '所属文章 ID（文章即自身）',
    `target_user_id`   BIGINT      NOT NULL COMMENT '被处置内容作者（唯一可申诉人）',
    `actor_id`         BIGINT      NOT NULL COMMENT '原处置人（申诉复核须回避）',
    `origin`           VARCHAR(16) NOT NULL COMMENT 'DIRECT / REPORT',
    `report_id`        BIGINT               DEFAULT NULL COMMENT '来源举报 ID',
    `reason`           VARCHAR(300)         DEFAULT NULL COMMENT '处置原因',
    `before_status`    VARCHAR(24) NOT NULL COMMENT '文章 PUBLISHED / 评论 VISIBLE',
    `after_status`     VARCHAR(24) NOT NULL COMMENT '文章 ARCHIVED / 评论 REMOVED',
    `appealable`       TINYINT     NOT NULL DEFAULT 1 COMMENT '是否可申诉',
    `appeal_deadline`  DATETIME    NOT NULL COMMENT '申诉截止时间（处置后 7 天）',
    `create_time`      DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_moderation_action_owner` (`target_user_id`, `create_time`),
    KEY `idx_moderation_action_target` (`target_type`, `target_id`, `create_time`),
    KEY `idx_moderation_action_report` (`report_id`),
    CONSTRAINT `ck_moderation_action_type` CHECK (`action_type` IN ('ARTICLE_TAKEDOWN', 'COMMENT_REMOVE')),
    CONSTRAINT `ck_moderation_action_target` CHECK (`target_type` IN ('ARTICLE', 'COMMENT')),
    CONSTRAINT `ck_moderation_action_origin` CHECK (`origin` IN ('DIRECT', 'REPORT'))
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci COMMENT ='内容处置记录：每处置可申诉一次（7 天）';

-- 3) 申诉：同一处置只能一次（action_id 唯一），状态 PENDING_REVIEW / UPHELD / OVERTURNED。
CREATE TABLE IF NOT EXISTS `t_community_appeal`
(
    `id`             BIGINT      NOT NULL COMMENT '主键（雪花 ID）',
    `action_id`      BIGINT      NOT NULL COMMENT '处置记录 ID',
    `appellant_id`   BIGINT      NOT NULL COMMENT '申诉人（= 被处置内容作者）',
    `article_id`     BIGINT               DEFAULT NULL COMMENT '所属文章 ID',
    `target_type`    VARCHAR(16) NOT NULL COMMENT 'ARTICLE / COMMENT',
    `target_id`      BIGINT      NOT NULL COMMENT '被处置对象 ID',
    `reason`         VARCHAR(500) NOT NULL COMMENT '申诉说明',
    `status`         VARCHAR(24) NOT NULL DEFAULT 'PENDING_REVIEW' COMMENT 'PENDING_REVIEW / UPHELD / OVERTURNED',
    `reviewer_id`    BIGINT               DEFAULT NULL COMMENT '复核人',
    `review_note`    VARCHAR(300)         DEFAULT NULL COMMENT '复核说明',
    `reviewed_at`    DATETIME             DEFAULT NULL COMMENT '复核时间',
    `create_time`    DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time`    DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_community_appeal_action` (`action_id`),
    KEY `idx_community_appeal_status` (`status`, `create_time`),
    KEY `idx_community_appeal_appellant` (`appellant_id`, `create_time`),
    CONSTRAINT `ck_community_appeal_target` CHECK (`target_type` IN ('ARTICLE', 'COMMENT')),
    CONSTRAINT `ck_community_appeal_status` CHECK (`status` IN ('PENDING_REVIEW', 'UPHELD', 'OVERTURNED'))
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci COMMENT ='内容处置申诉：一次、限时、非原处置人复核';

-- 4) 只追加审核记录（无 update_time；应用 Mapper 仅 INSERT/SELECT）。
CREATE TABLE IF NOT EXISTS `t_moderation_audit_log`
(
    `id`             BIGINT      NOT NULL COMMENT '主键（雪花 ID）',
    `actor_id`       BIGINT      NOT NULL COMMENT '操作人',
    `action`         VARCHAR(32) NOT NULL COMMENT '见设计 §6',
    `target_type`    VARCHAR(16) NOT NULL COMMENT 'ARTICLE / COMMENT / REPORT / APPEAL',
    `target_id`      BIGINT      NOT NULL COMMENT '对象 ID',
    `article_id`     BIGINT               DEFAULT NULL COMMENT '关联文章 ID',
    `target_user_id` BIGINT               DEFAULT NULL COMMENT '关联内容作者/申诉人',
    `reason`         VARCHAR(300)         DEFAULT NULL COMMENT '原因/处理说明',
    `before_status`  VARCHAR(32)          DEFAULT NULL COMMENT '动作前状态',
    `after_status`   VARCHAR(32)          DEFAULT NULL COMMENT '动作后状态',
    `detail`         VARCHAR(500)         DEFAULT NULL COMMENT '补充（来源举报/自动关闭等）',
    `trace_id`       VARCHAR(64)          DEFAULT NULL COMMENT '链路 traceId',
    `create_time`    DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    KEY `idx_moderation_audit_time` (`create_time`),
    KEY `idx_moderation_audit_target` (`target_type`, `target_id`),
    KEY `idx_moderation_audit_actor` (`actor_id`, `create_time`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci COMMENT ='社区审核记录（只追加：应用仅 INSERT/SELECT + 数据库触发器）';

CREATE TRIGGER `trg_moderation_audit_no_update`
    BEFORE UPDATE
    ON `t_moderation_audit_log`
    FOR EACH ROW
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'moderation audit log is append-only: UPDATE denied';

CREATE TRIGGER `trg_moderation_audit_no_delete`
    BEFORE DELETE
    ON `t_moderation_audit_log`
    FOR EACH ROW
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'moderation audit log is append-only: DELETE denied';
