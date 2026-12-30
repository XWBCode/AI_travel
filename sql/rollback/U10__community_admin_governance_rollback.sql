-- ============================================================
-- U10 · 回滚 M4-1 S2-2 管理员治理与审计（人工执行）
-- 警告：会删除审计、角色申请、初始化状态与限流数据；执行前必须先备份。
-- 回滚后旧 JWT 的 ver 声明不再需要；t_user.token_version 被删除。
-- ============================================================

DROP TRIGGER IF EXISTS `trg_admin_audit_no_update`;
DROP TRIGGER IF EXISTS `trg_admin_audit_no_delete`;

DROP TABLE IF EXISTS `t_admin_audit_head`;
DROP TABLE IF EXISTS `t_admin_audit_log`;
DROP TABLE IF EXISTS `t_admin_role_change`;
DROP TABLE IF EXISTS `t_bootstrap_attempt`;
DROP TABLE IF EXISTS `t_community_admin_state`;

ALTER TABLE `t_user` DROP COLUMN `token_version`;

-- 说明：不把 role 从 VARCHAR(32) 缩回 VARCHAR(16)，避免截断已存在的 COMMUNITY_MODERATOR/长角色数据。
-- 删除 V10 的 Flyway 历史行，保证修复问题后重新启动可再次正向迁移 V10（否则 Flyway 会误以为已执行）。
DELETE FROM `flyway_schema_history`
WHERE `version` = '10'
  AND `success` = 1;
