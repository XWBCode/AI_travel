-- ============================================================
-- U13 · 回滚 M4-1 S2-5 社区通知闭环（人工执行）
-- 警告：会删除 COMMUNITY 前缀的站内通知；旧计划通知保留。执行前建议备份。
-- ============================================================

DELETE FROM `t_notification` WHERE `type` LIKE 'COMMUNITY%';

ALTER TABLE `t_notification`
    DROP COLUMN `link`;

DELETE FROM `flyway_schema_history`
WHERE `version` = '13'
  AND `success` = 1;
