-- 归属：analytics（平台 SPI 计划 K1，设计变更 platform-spi #400–#419）。引流页「来源归因」「模块与数据表」；评审页 B10、B11。
--   ana_touchpoint：落地触点（UTM / 来源域名归类）；按退出制采集（分析用途 DENIED / WITHDRAWN 或 GPC 不记）；保留 13 个月（analytics.touchpoint-purge）。
--   ana_short_link：短链（目标只能是本站买家站页面）；ana_link_click_hourly：点击按小时 × 设备大类累加，不存逐条明细、IP 与 UA。
--   ana_order_anon：归因输入快照（OrderPaid 时取订单上保存的匿名访客 id）；ana_order_attribution：三种模型的归因结果。
-- 时间一律 UTC DATETIME(3)；金额 DECIMAL(18,2) + currency CHAR(3)。
CREATE TABLE ana_touchpoint (
  id             BIGINT        NOT NULL,
  anon_id        VARCHAR(40)   NOT NULL COMMENT '第一方 Cookie yy_aid 的随机 id',
  user_id        BIGINT        NULL COMMENT '登录合并后的用户',
  occurred_at    DATETIME(3)   NOT NULL,
  source         VARCHAR(32)   NOT NULL,
  medium         VARCHAR(32)   NULL,
  campaign       VARCHAR(64)   NULL,
  content        VARCHAR(64)   NULL,
  short_link_id  BIGINT        NULL,
  referrer_host  VARCHAR(255)  NULL COMMENT '只存主机名',
  landing_type   VARCHAR(16)   NOT NULL COMMENT 'HOME / PRODUCT / CATEGORY / CAMPAIGN / OTHER',
  is_direct      TINYINT       NOT NULL DEFAULT 0,
  created_at     DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  KEY idx_anon_time (anon_id, occurred_at),
  KEY idx_user_time (user_id, occurred_at),
  KEY idx_occurred (occurred_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '落地触点（第一方，保留 13 个月）';

CREATE TABLE ana_short_link (
  id           BIGINT         NOT NULL,
  code         VARCHAR(10)    NOT NULL,
  target_url   VARCHAR(1024)  NOT NULL,
  utm          JSON           NULL COMMENT 'utm_source / utm_medium / utm_campaign / utm_content',
  variant_id   BIGINT         NULL,
  campaign_id  BIGINT         NULL,
  status       VARCHAR(16)    NOT NULL COMMENT 'ACTIVE / DISABLED',
  created_by   BIGINT         NOT NULL,
  created_at   DATETIME(3)    NOT NULL,
  updated_at   DATETIME(3)    NOT NULL,
  version      INT            NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_code (code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_bin COMMENT '短链（码区分大小写）';

CREATE TABLE ana_link_click_hourly (
  short_link_id  BIGINT       NOT NULL,
  hour           DATETIME(3)  NOT NULL COMMENT 'UTC 整点',
  device_class   VARCHAR(16)  NOT NULL COMMENT 'MOBILE / TABLET / DESKTOP / UNKNOWN',
  clicks         INT          NOT NULL DEFAULT 0,
  bot_clicks     INT          NOT NULL DEFAULT 0,
  updated_at     DATETIME(3)  NOT NULL,
  PRIMARY KEY (short_link_id, hour, device_class)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '短链点击小时汇总（不存明细与 IP）';

CREATE TABLE ana_order_anon (
  order_no    VARCHAR(32)  NOT NULL,
  anon_id     VARCHAR(40)  NULL,
  user_id     BIGINT       NOT NULL,
  biz_code    VARCHAR(64)  NOT NULL DEFAULT '',
  paid_at     DATETIME(3)  NOT NULL,
  created_at  DATETIME(3)  NOT NULL,
  PRIMARY KEY (order_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '归因输入快照（子单）';

CREATE TABLE ana_order_attribution (
  id             BIGINT         NOT NULL,
  order_no       VARCHAR(32)    NOT NULL,
  model          VARCHAR(16)    NOT NULL COMMENT 'LAST_NON_DIRECT / FIRST / LINEAR',
  touchpoint_id  BIGINT         NULL COMMENT '无触点时为空（source = direct）',
  source         VARCHAR(32)    NOT NULL,
  medium         VARCHAR(32)    NULL,
  campaign       VARCHAR(64)    NULL,
  content        VARCHAR(64)    NULL,
  weight         DECIMAL(9,6)   NOT NULL,
  revenue        DECIMAL(18,2)  NOT NULL,
  currency       CHAR(3)        NOT NULL,
  margin         DECIMAL(18,2)  NULL COMMENT 'K3 接账本前为空',
  biz_code       VARCHAR(64)    NOT NULL DEFAULT '',
  paid_at        DATETIME(3)    NOT NULL,
  created_at     DATETIME(3)    NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_order_model_tp (order_no, model, touchpoint_id),
  KEY idx_paid (paid_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '订单归因结果（三种模型）';
