-- 归属：analytics（平台 SPI 计划 K3，设计变更 platform-spi #420–#439）。引流页「来源归因」5（自报来源）与「报表」。
--   ana_order_survey：支付成功页问卷，每个子单一行（一个父单只问一次，答案写到父单下每个子单；跳过记 SKIPPED，之后不再问）。
--   ana_daily_channel_stats：按业务日（America/Los_Angeles）× 归因模型 × 来源四元组的日汇总（analytics.daily-channel-stats 每小时滚动重算）。
--   ana_order_package：子单的出库包裹（PackageShipped），用于按包裹号读账本 COGS 凭证算毛利（只对已发货子单）。
--   ana_order_anon 增列：parent_order_no、first_order（OrderPaid.isFirstPaidOrderOfAccount，K3 之前的行为空）、shipped_at（OrderShipped 全部发出）。
-- 唯一键里的 medium / campaign / content 不允许 NULL（空串代替），否则 MySQL 唯一键对 NULL 不去重。
CREATE TABLE ana_order_survey (
  order_no         VARCHAR(32)   NOT NULL,
  parent_order_no  VARCHAR(32)   NOT NULL,
  user_id          BIGINT        NOT NULL,
  answer           VARCHAR(16)   NOT NULL COMMENT 'PINTEREST / INSTAGRAM / FACEBOOK / TIKTOK / GOOGLE / FRIEND / OTHER / SKIPPED',
  other_text       VARCHAR(200)  NULL COMMENT '仅 OTHER；含邮箱、电话时丢弃',
  answered_at      DATETIME(3)   NOT NULL,
  PRIMARY KEY (order_no),
  KEY idx_parent (parent_order_no),
  KEY idx_answered (answered_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '支付后自报来源（每单只答一次）';

CREATE TABLE ana_daily_channel_stats (
  stat_date      DATE           NOT NULL COMMENT '业务日（America/Los_Angeles）',
  model          VARCHAR(16)    NOT NULL COMMENT 'LAST_NON_DIRECT / FIRST / LINEAR',
  source         VARCHAR(32)    NOT NULL,
  medium         VARCHAR(32)    NOT NULL DEFAULT '',
  campaign       VARCHAR(64)    NOT NULL DEFAULT '',
  content        VARCHAR(64)    NOT NULL DEFAULT '',
  clicks         INT            NOT NULL DEFAULT 0 COMMENT '短链真人点击（不含机器人）',
  sessions       INT            NOT NULL DEFAULT 0 COMMENT '落地触点数（访问）',
  orders         DECIMAL(14,6)  NOT NULL DEFAULT 0 COMMENT '归因订单数（子单；线性模型为权重和）',
  revenue        DECIMAL(18,2)  NOT NULL DEFAULT 0,
  margin         DECIMAL(18,2)  NULL COMMENT '只含已发货且成本已入账的子单；没有则为空',
  margin_orders  DECIMAL(14,6)  NOT NULL DEFAULT 0 COMMENT '计入毛利的订单数（同 orders 口径）',
  new_customers  INT            NOT NULL DEFAULT 0 COMMENT '首单买家去重数',
  currency       CHAR(3)        NOT NULL DEFAULT 'USD',
  updated_at     DATETIME(3)    NOT NULL,
  PRIMARY KEY (stat_date, model, source, medium, campaign, content)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '流量分析日汇总';

CREATE TABLE ana_order_package (
  order_no       VARCHAR(32)  NOT NULL,
  package_no     VARCHAR(40)  NOT NULL,
  cost_expected  TINYINT      NOT NULL COMMENT '出库事件带成本（账本应有 COGS 凭证）',
  shipped_at     DATETIME(3)  NOT NULL,
  created_at     DATETIME(3)  NOT NULL,
  PRIMARY KEY (order_no, package_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '子单出库包裹（毛利读账本用）';

ALTER TABLE ana_order_anon
  ADD COLUMN parent_order_no VARCHAR(32) NULL AFTER order_no,
  ADD COLUMN first_order     TINYINT     NULL COMMENT '账号首个已付父单（K3 之前的行为空）' AFTER biz_code,
  ADD COLUMN shipped_at      DATETIME(3) NULL COMMENT '子单全部发出时间（OrderShipped）' AFTER paid_at,
  ADD KEY idx_shipped (shipped_at);
