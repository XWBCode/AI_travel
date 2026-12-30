-- ============================================================
-- U9 · 社区模块回滚（人工执行）
-- 警告：会删除社区文章、评论、点赞、收藏全部数据，执行前先备份。
-- ============================================================

DROP TABLE IF EXISTS `t_community_favorite`;
DROP TABLE IF EXISTS `t_community_like`;
DROP TABLE IF EXISTS `t_community_comment`;
DROP TABLE IF EXISTS `t_community_article`;
