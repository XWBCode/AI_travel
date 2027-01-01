-- ============================================================
-- U11 · 回滚 M4-1 S2-3 社区举报、申诉与审核记录（人工执行）
-- 警告：会删除举报、处置、申诉与审核记录数据；执行前必须先备份。
-- ============================================================

DROP TRIGGER IF EXISTS `trg_moderation_audit_no_update`;
DROP TRIGGER IF EXISTS `trg_moderation_audit_no_delete`;

DROP TABLE IF EXISTS `t_moderation_audit_log`;
DROP TABLE IF EXISTS `t_community_appeal`;
DROP TABLE IF EXISTS `t_moderation_action`;
DROP TABLE IF EXISTS `t_community_report`;

-- 删除 V11 的 Flyway 历史行，便于修复后重新执行正向迁移。
DELETE FROM `flyway_schema_history`
WHERE `version` = '11'
  AND `success` = 1;
