-- 归属：config。平台 SPI 计划 A2（设计变更 platform-spi #4–#8）：业务身份注册表（工程与规范“商业能力 SPI 与业务身份规范”§业务身份规范）。
-- 编码域名式、最具体在左；父身份 = 去掉最左一段（parent_code 冗余存放，便于后台展示与校验）。停用的身份不能再产生新订单，存量订单照常走完。
CREATE TABLE biz_identity (
  code         VARCHAR(64)   NOT NULL PRIMARY KEY COMMENT '如 self.vsmall.2c；分段 [业务形态.]商家.站点.模式',
  name         VARCHAR(128)  NOT NULL COMMENT '后台显示名',
  parent_code  VARCHAR(64)   NULL     COMMENT '父身份编码；根为 NULL',
  status       VARCHAR(16)   NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE / DISABLED',
  version      INT           NOT NULL DEFAULT 1,
  created_by   BIGINT        NOT NULL DEFAULT 0 COMMENT '0 = 系统（迁移预置）',
  created_at   DATETIME(3)   NOT NULL,
  updated_by   BIGINT        NOT NULL DEFAULT 0,
  updated_at   DATETIME(3)   NOT NULL,
  KEY idx_parent (parent_code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '业务身份注册表（谁的哪一类生意：选实现、选配置、算账归属）';

INSERT INTO biz_identity (code, name, parent_code, status, created_at, updated_at) VALUES
  ('2c',                        '面向消费者',         NULL,             'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('vsmall.2c',                 '站点 vsmall.cc',     '2c',             'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('self.vsmall.2c',            '自营',               'vsmall.2c',      'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('voucher.self.vsmall.2c',    '自营 · 服务券',      'self.vsmall.2c', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('credential.self.vsmall.2c', '自营 · 电子凭证',    'self.vsmall.2c', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('dropship.self.vsmall.2c',   '自营 · 供应商直发',  'self.vsmall.2c', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
