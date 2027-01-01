-- ============================================================
-- U14 · 回滚 M4-1 S4-1 账号注销、数据导出与删除重放（人工执行）
-- 警告：会删除注销/导出/隐私审计表与 pending_deletion 标记；冷静期中已隐藏的内容将置为 deleted=1。
-- 不删除独立删除台账文件；不恢复已注销/已匿名的用户。执行前必须备份。
-- ============================================================

UPDATE `t_community_article` SET `deleted` = 1 WHERE `pending_deletion` = 1 AND `deleted` = 0;
UPDATE `t_community_comment` SET `deleted` = 1 WHERE `pending_deletion` = 1 AND `deleted` = 0;

ALTER TABLE `t_community_article` DROP COLUMN `pending_deletion`;
ALTER TABLE `t_community_comment` DROP COLUMN `pending_deletion`;

DROP TRIGGER IF EXISTS `trg_privacy_audit_no_update`;
DROP TRIGGER IF EXISTS `trg_privacy_audit_no_delete`;

DROP TABLE IF EXISTS `t_privacy_audit_log`;
DROP TABLE IF EXISTS `t_account_export_request`;
DROP TABLE IF EXISTS `t_account_deletion_request`;

DELETE FROM `flyway_schema_history`
WHERE `version` = '14'
  AND `success` = 1;
