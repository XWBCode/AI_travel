-- ============================================================
-- V9 · 旅行社区（M4+ 社区模块 MVP）
--
-- 背景：社区此前只有前端占位页，设计文档只列了实体清单，没有建表/接口。
-- 本次先落地可用的「游记/攻略」垂直切片：文章、评论、点赞、收藏。
--
-- 安全与合规口径（D-09 尚未正式定案，本机 dev 采用保守默认）：
--   1. 先审后发：所有文章必须经过管理员审核（PENDING -> PUBLISHED）才公开；
--      用户不能把自己的文章直接改成 PUBLISHED。
--   2. 用户只能由「自己的已完成行程」显式生成文章草稿，并标记 ai_generated=1；
--      不自动发布，也不把私人计划自动暴露到社区。
--   3. UGC 文本不存 HTML，只存 Markdown 原文；前端渲染前必须做白名单清洗。
--   4. 本轮不接图片/文件上传，不接 RAG/向量库。
--
-- 约定：主键 BIGINT 雪花 ID；文章/评论继承 BaseEntity（逻辑删除）；
-- 点赞/收藏是用户-文章关系，采用物理删除 + 唯一索引，取消后可再次点赞/收藏，
-- 因此这两张关系表不使用 deleted 列（否则重复点赞会撞历史逻辑删除行）。
-- 计数列是列表/详情读取的派生缓存，由 Service 在同一事务内原子增减；
-- 真实列表过滤始终以 status + deleted 为准，计数器不会决定可见性。
--
-- 回滚：sql/rollback/U9__community_rollback.sql
-- ============================================================

CREATE TABLE IF NOT EXISTS `t_community_article`
(
    `id`                BIGINT       NOT NULL COMMENT '主键（雪花 ID）',
    `user_id`           BIGINT       NOT NULL COMMENT '作者用户 ID',
    `plan_id`           BIGINT                DEFAULT NULL COMMENT '来源行程 ID；非行程生成的文章为 NULL',
    `title`             VARCHAR(100) NOT NULL COMMENT '标题',
    `summary`           VARCHAR(300) NOT NULL DEFAULT '' COMMENT '摘要',
    `content`           MEDIUMTEXT   NOT NULL COMMENT 'Markdown 原文（不存 HTML）',
    `category`          VARCHAR(32)  NOT NULL COMMENT '分类：游记攻略/美食/住宿/交通/行程灵感/其他',
    `destination`       VARCHAR(64)           DEFAULT NULL COMMENT '关联目的地',
    `days`              INT                   DEFAULT NULL COMMENT '行程天数',
    `tags`              VARCHAR(255) NOT NULL DEFAULT '' COMMENT '逗号分隔标签',
    `ai_generated`      TINYINT      NOT NULL DEFAULT 0 COMMENT '1=由 AI 行程自动整理（必须由用户确认后提交）',
    `status`            VARCHAR(16)  NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/PENDING/PUBLISHED/REJECTED/ARCHIVED',
    `reject_reason`     VARCHAR(300)          DEFAULT NULL COMMENT '驳回或下架原因',
    `view_count`        INT          NOT NULL DEFAULT 0,
    `like_count`        INT          NOT NULL DEFAULT 0,
    `favorite_count`    INT          NOT NULL DEFAULT 0,
    `comment_count`     INT          NOT NULL DEFAULT 0,
    `submitted_at`      DATETIME              DEFAULT NULL COMMENT '最近提交审核时间',
    `reviewed_at`       DATETIME              DEFAULT NULL COMMENT '最近审核/下架时间',
    `reviewed_by`       BIGINT                DEFAULT NULL COMMENT '审核管理员用户 ID',
    `published_at`      DATETIME              DEFAULT NULL COMMENT '首次通过审核时间',
    `create_time`       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time`       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    `deleted`           TINYINT      NOT NULL DEFAULT 0,
    PRIMARY KEY (`id`),
    KEY `idx_community_article_feed` (`status`, `deleted`, `published_at`),
    KEY `idx_community_article_user` (`user_id`, `deleted`, `update_time`),
    KEY `idx_community_article_category` (`category`, `status`, `deleted`),
    KEY `idx_community_article_plan` (`plan_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci COMMENT ='社区文章：先审后发，UGC 仅存 Markdown 原文';

CREATE TABLE IF NOT EXISTS `t_community_comment`
(
    `id`          BIGINT       NOT NULL COMMENT '主键（雪花 ID）',
    `article_id`  BIGINT       NOT NULL COMMENT '文章 ID',
    `user_id`     BIGINT       NOT NULL COMMENT '评论者用户 ID',
    `content`     VARCHAR(500) NOT NULL COMMENT '评论正文（纯文本，展示时转义）',
    `create_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    `deleted`     TINYINT      NOT NULL DEFAULT 0,
    PRIMARY KEY (`id`),
    KEY `idx_community_comment_article` (`article_id`, `deleted`, `create_time`),
    KEY `idx_community_comment_user` (`user_id`, `deleted`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci COMMENT ='社区评论（仅已发布文章可评论）';

CREATE TABLE IF NOT EXISTS `t_community_like`
(
    `id`          BIGINT   NOT NULL COMMENT '主键（雪花 ID）',
    `article_id`  BIGINT   NOT NULL COMMENT '文章 ID',
    `user_id`     BIGINT   NOT NULL COMMENT '点赞用户 ID',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_community_like_article_user` (`article_id`, `user_id`),
    KEY `idx_community_like_user` (`user_id`, `create_time`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci COMMENT ='文章点赞（物理删除，取消后可重新点赞）';

CREATE TABLE IF NOT EXISTS `t_community_favorite`
(
    `id`          BIGINT   NOT NULL COMMENT '主键（雪花 ID）',
    `article_id`  BIGINT   NOT NULL COMMENT '文章 ID',
    `user_id`     BIGINT   NOT NULL COMMENT '收藏用户 ID',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_community_favorite_article_user` (`article_id`, `user_id`),
    KEY `idx_community_favorite_user` (`user_id`, `create_time`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci COMMENT ='文章收藏（物理删除，取消后可重新收藏）';
