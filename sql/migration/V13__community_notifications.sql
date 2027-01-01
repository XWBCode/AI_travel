-- ============================================================
-- V13 · M4-1 S2-5 社区审核与治理通知闭环
-- 依据：docs/design/18-M4-1-S2-5-通知闭环设计.md
-- 复用 t_notification；仅增加站内跳转路由 link（旧计划通知为 NULL）。
-- 回滚：sql/rollback/U13__community_notifications_rollback.sql（会删除 COMMUNITY_* 通知与 link 列）
-- ============================================================

ALTER TABLE `t_notification`
    ADD COLUMN `link` VARCHAR(255) DEFAULT NULL COMMENT '站内跳转路由（社区通知；旧计划通知为 NULL）' AFTER `ref_id`,
    MODIFY COLUMN `type` VARCHAR(32) NOT NULL COMMENT 'PLAN_* / ADJUSTMENT_CONFIRMED / COMMUNITY_*';
