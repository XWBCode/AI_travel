-- ============================================================
-- U12 · 回滚 M4-1 S2-4 敏感内容辅助审核与人工复核（人工执行）
-- 警告：会删除规则/规则集/扫描、SCAN 来源处置记录及其申诉，并隐藏未发布评论；执行前必须备份。
-- 审核记录（t_moderation_audit_log）是只追加表，其中历史记录保留、不删除。
-- ============================================================

-- 1) 移除 SCAN 来源处置记录与对应申诉，再把 origin 约束恢复为 V11 口径
DELETE FROM `t_community_appeal`
WHERE `action_id` IN (SELECT `id` FROM `t_moderation_action` WHERE `origin` = 'SCAN');
DELETE FROM `t_moderation_action` WHERE `origin` = 'SCAN';

ALTER TABLE `t_moderation_action`
    DROP CHECK `ck_moderation_action_origin`,
    ADD CONSTRAINT `ck_moderation_action_origin` CHECK (`origin` IN ('DIRECT', 'REPORT'));

-- 2) 回滚前先把未发布评论隐藏，避免待审/驳回评论在失去 status 后变成公开可见
UPDATE `t_community_comment`
SET `deleted` = 1, `update_time` = NOW()
WHERE `status` <> 'PUBLISHED' AND `deleted` = 0;

DROP INDEX `idx_community_comment_article_status` ON `t_community_comment`;
DROP INDEX `idx_community_comment_status` ON `t_community_comment`;

ALTER TABLE `t_community_comment`
    DROP CHECK `ck_community_comment_status`,
    DROP COLUMN `reviewed_at`,
    DROP COLUMN `reviewed_by`,
    DROP COLUMN `reject_reason`,
    DROP COLUMN `status`;

-- 3) 删除规则/扫描表与 V12 Flyway 历史行
DROP TABLE IF EXISTS `t_moderation_scan`;
DROP TABLE IF EXISTS `t_moderation_rule`;
DROP TABLE IF EXISTS `t_moderation_ruleset`;

DELETE FROM `flyway_schema_history`
WHERE `version` = '12'
  AND `success` = 1;
