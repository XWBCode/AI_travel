-- ============================================================
-- V12 · M4-1 S2-4 敏感内容辅助审核与人工复核
-- 依据：docs/design/17-M4-1-S2-4-敏感内容辅助审核与人工复核-设计.md
-- 回滚：sql/rollback/U12__community_content_screening_rollback.sql（销毁规则/扫描/待审复核数据）
-- ============================================================

-- 1) 规则集版本（同一时刻仅一个 ACTIVE；旧版本保留为 ARCHIVED）
CREATE TABLE IF NOT EXISTS `t_moderation_ruleset`
(
    `version`      VARCHAR(16) NOT NULL COMMENT '规则集版本，如 v1',
    `status`       VARCHAR(16) NOT NULL COMMENT 'ACTIVE / ARCHIVED',
    `note`         VARCHAR(255)         DEFAULT NULL COMMENT '版本说明/变更记录',
    `create_time`  DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `activated_at` DATETIME             DEFAULT NULL COMMENT '启用时间',
    PRIMARY KEY (`version`),
    CONSTRAINT `ck_moderation_ruleset_status` CHECK (`status` IN ('ACTIVE', 'ARCHIVED'))
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci COMMENT ='敏感内容辅助筛查规则集版本';

-- 2) 规则（关键词/正则；只做辅助识别，不能单独成为终局处罚依据）
CREATE TABLE IF NOT EXISTS `t_moderation_rule`
(
    `id`               BIGINT       NOT NULL COMMENT '规则 ID（种子用固定小整数；后续新增用雪花 ID）',
    `ruleset_version`  VARCHAR(16)  NOT NULL COMMENT '所属规则集版本',
    `code`             VARCHAR(48)  NOT NULL COMMENT '规则代码（版本内唯一）',
    `name`             VARCHAR(64)  NOT NULL COMMENT '审核台可读名称',
    `category`         VARCHAR(32)  NOT NULL COMMENT 'CONTACT/DIVERSION/FRAUD/PROHIBITED/MISLEADING/QUALITY',
    `severity`         VARCHAR(8)   NOT NULL COMMENT 'HIGH/MEDIUM/LOW',
    `action_hint`      VARCHAR(16)  NOT NULL COMMENT 'HOLD=评论转待审；FLAG=仅提示',
    `pattern_type`     VARCHAR(16)  NOT NULL COMMENT 'KEYWORD / REGEX',
    `pattern`          VARCHAR(500) NOT NULL COMMENT '关键词或 Java 正则',
    `case_insensitive` TINYINT      NOT NULL DEFAULT 1 COMMENT '1=忽略大小写',
    `description`      VARCHAR(255)          DEFAULT NULL COMMENT '规则说明',
    `enabled`          TINYINT      NOT NULL DEFAULT 1 COMMENT '1=生效；0=停用',
    `create_time`      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_moderation_rule_version_code` (`ruleset_version`, `code`),
    KEY `idx_moderation_rule_version` (`ruleset_version`, `enabled`),
    CONSTRAINT `ck_moderation_rule_severity` CHECK (`severity` IN ('HIGH', 'MEDIUM', 'LOW')),
    CONSTRAINT `ck_moderation_rule_action` CHECK (`action_hint` IN ('HOLD', 'FLAG')),
    CONSTRAINT `ck_moderation_rule_pattern_type` CHECK (`pattern_type` IN ('KEYWORD', 'REGEX'))
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci COMMENT ='敏感内容辅助规则（版本化、可解释；人工最终裁决）';

-- 3) 扫描记录：每次文章提交/评论创建一条；审核提示取最新一条
CREATE TABLE IF NOT EXISTS `t_moderation_scan`
(
    `id`              BIGINT      NOT NULL COMMENT '主键（雪花 ID）',
    `target_type`     VARCHAR(16) NOT NULL COMMENT 'ARTICLE / COMMENT',
    `target_id`       BIGINT      NOT NULL COMMENT '目标 ID',
    `article_id`      BIGINT               DEFAULT NULL COMMENT '所属文章 ID（文章即自身）',
    `author_id`       BIGINT               DEFAULT NULL COMMENT '内容作者 ID',
    `ruleset_version` VARCHAR(32) NOT NULL COMMENT '使用的规则集版本；不可用时 UNAVAILABLE',
    `risk_level`      VARCHAR(8)           DEFAULT NULL COMMENT 'HIGH/MEDIUM/LOW；未命中为 NULL',
    `hold`            TINYINT     NOT NULL DEFAULT 0 COMMENT '是否命中 HOLD 或故障转人工',
    `hit_count`       INT         NOT NULL DEFAULT 0 COMMENT '命中条数',
    `hits_json`       TEXT                 DEFAULT NULL COMMENT '命中数组（规则名/级别/版本/证据）',
    `create_time`     DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_moderation_scan_target` (`target_type`, `target_id`, `id`),
    KEY `idx_moderation_scan_time` (`create_time`),
    KEY `idx_moderation_scan_article` (`article_id`),
    CONSTRAINT `ck_moderation_scan_target` CHECK (`target_type` IN ('ARTICLE', 'COMMENT')),
    CONSTRAINT `ck_moderation_scan_risk` CHECK (`risk_level` IS NULL OR `risk_level` IN ('HIGH', 'MEDIUM', 'LOW'))
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci COMMENT ='内容辅助筛查记录（非不可变审计；关键处置写入审核记录）';

-- 4) 种子规则集 v1（9 条保守规则；只有 HOLD 命中会让评论转待审，FLAG 仅提示）
INSERT INTO `t_moderation_ruleset` (`version`, `status`, `note`, `activated_at`)
VALUES ('v1', 'ACTIVE', 'S2-4 初始规则集：联系方式/站外导流/诈骗/违禁内容 HOLD，夸大/可疑金融/标题党 FLAG', NOW());

INSERT INTO `t_moderation_rule`
    (`id`, `ruleset_version`, `code`, `name`, `category`, `severity`, `action_hint`, `pattern_type`, `pattern`, `case_insensitive`, `description`, `enabled`)
VALUES
    (1, 'v1', 'CONTACT_PHONE', '联系方式（手机号）', 'CONTACT', 'HIGH', 'HOLD', 'REGEX',
     '(?<![0-9])1[3-9][0-9]{9}(?![0-9])', 0, '识别中国大陆 11 位手机号；命中后转人工复核，证据脱敏', 1),
    (2, 'v1', 'EXTERNAL_URL', '站外链接', 'DIVERSION', 'HIGH', 'HOLD', 'REGEX',
     '(https?://|www[.])[A-Za-z0-9._~:/?#@!$&()*+,;=%-]+', 1, '识别 http(s)://、www. 或域名链接；转人工复核', 1),
    (3, 'v1', 'ADD_WECHAT', '引导加微信/QQ', 'DIVERSION', 'HIGH', 'HOLD', 'REGEX',
     '(加|添加|联系).{0,4}(微信|vx|v信|威信|薇信|qq|扣扣)|微信[ :：]*[A-Za-z0-9_-]{5,}|(vx|v信|qq|扣扣)[ :：]*[A-Za-z0-9_-]{5,}|加我(微信|vx|v信|qq)', 1, '识别引导添加微信/QQ 或留账号的导流话术', 1),
    (4, 'v1', 'OFF_PLATFORM_CONTACT', '私下交易/导流话术', 'DIVERSION', 'HIGH', 'HOLD', 'REGEX',
     '私聊|私信我|扫码(加|联系|领取|进群)|扫我|加群|进群|关注.{0,4}公众号|公众号.{0,6}(回复|领取|下单|购买)', 1, '识别私聊/进群/公众号导流等站外联系引导', 1),
    (5, 'v1', 'FRAUD_SERVICE', '刷单、返现或非法代办', 'FRAUD', 'HIGH', 'HOLD', 'REGEX',
     '刷单|刷好评|返现|返利|代开发票|办证|套现|无抵押贷款|博彩|赌博|投注|带单|稳赚|日赚|躺赚', 0, '识别刷单返现、非法代办、赌博投注、稳赚话术', 1),
    (6, 'v1', 'PROHIBITED_CONTENT', '涉黄赌毒或违禁品', 'PROHIBITED', 'HIGH', 'HOLD', 'REGEX',
     '色情|约炮|招嫖|卖淫|毒品|枪支|迷药|代孕|洗钱|裸聊', 0, '识别涉黄涉毒/违禁品等高风险词；仅转人工复核，不自动处罚', 1),
    (7, 'v1', 'EXAGGERATED_CLAIM', '绝对化承诺/夸大宣传', 'MISLEADING', 'MEDIUM', 'FLAG', 'REGEX',
     '100%|绝对(靠谱|安全|有效|最低|最好)|全网最低|保证(最低价|最好|安全|有票|入住)|内部渠道|内部票|低价代订', 0, '识别绝对化/夸大承诺；仅提示，不拦截发布', 1),
    (8, 'v1', 'SUSPICIOUS_FINANCE', '可疑金融/兼职', 'FRAUD', 'MEDIUM', 'FLAG', 'REGEX',
     '贷款|办卡|提额|兼职日结|高薪兼职|刷流水|内幕消息', 0, '识别可疑贷款/兼职/内幕话术；仅提示，不拦截发布', 1),
    (9, 'v1', 'TITLE_CLICKBAIT', '标题党/夸大措辞', 'QUALITY', 'LOW', 'FLAG', 'REGEX',
     '震惊|速看|不看后悔|最后一天|全网疯抢', 0, '识别标题党措辞；仅提示，不拦截发布', 1);

-- 5) 评论状态：已有评论默认 PUBLISHED；仅 PUBLISHED 公开并计入 comment_count
ALTER TABLE `t_community_comment`
    ADD COLUMN `status` VARCHAR(16) NOT NULL DEFAULT 'PUBLISHED' COMMENT 'PUBLISHED/PENDING/REJECTED' AFTER `content`,
    ADD COLUMN `reject_reason` VARCHAR(300) DEFAULT NULL COMMENT '人工驳回原因' AFTER `status`,
    ADD COLUMN `reviewed_by` BIGINT DEFAULT NULL COMMENT '人工复核人' AFTER `reject_reason`,
    ADD COLUMN `reviewed_at` DATETIME DEFAULT NULL COMMENT '人工复核时间' AFTER `reviewed_by`,
    ADD KEY `idx_community_comment_status` (`status`, `deleted`, `create_time`),
    ADD KEY `idx_community_comment_article_status` (`article_id`, `status`, `deleted`, `create_time`),
    ADD CONSTRAINT `ck_community_comment_status` CHECK (`status` IN ('PUBLISHED', 'PENDING', 'REJECTED'));

-- 6) 处置来源增加 SCAN（人工驳回待审评论生成的 COMMENT_REMOVE）
ALTER TABLE `t_moderation_action`
    DROP CHECK `ck_moderation_action_origin`,
    ADD CONSTRAINT `ck_moderation_action_origin` CHECK (`origin` IN ('DIRECT', 'REPORT', 'SCAN'));
