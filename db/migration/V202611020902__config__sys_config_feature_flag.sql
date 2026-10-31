-- 归属：config（平台配置模块 platform-config）。
-- 设计补充：设计文档只描述了字段含义（工程与交付规范 §4、§8），此处为首版表结构，待回写设计文档。
CREATE TABLE sys_config (
  config_key   VARCHAR(128)  NOT NULL COMMENT '小写点分，如 trade.payment-timeout',
  config_value VARCHAR(2048) NOT NULL,
  value_type   VARCHAR(16)   NOT NULL COMMENT 'STRING / INT / LONG / BOOL / DURATION / JSON',
  description  VARCHAR(255)  NOT NULL DEFAULT '',
  version      INT           NOT NULL DEFAULT 0 COMMENT '乐观锁',
  updated_by   BIGINT        NOT NULL DEFAULT 0 COMMENT '员工 id，0 = 系统',
  created_at   DATETIME(3)   NOT NULL,
  updated_at   DATETIME(3)   NOT NULL,
  PRIMARY KEY (config_key)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '运行时可调参数（带本地缓存，管理后台可改并记审计）';

CREATE TABLE feature_flag (
  flag_key    VARCHAR(128) NOT NULL COMMENT '小写点分，如 checkout.paypal',
  enabled     TINYINT(1)   NOT NULL DEFAULT 0,
  rules       JSON         NULL COMMENT '{"envs":[],"userIds":[],"sellerIds":[],"percentage":0-100}；为空 = 开启后全量',
  description VARCHAR(255) NOT NULL DEFAULT '',
  version     INT          NOT NULL DEFAULT 0 COMMENT '乐观锁',
  updated_by  BIGINT       NOT NULL DEFAULT 0,
  created_at  DATETIME(3)  NOT NULL,
  updated_at  DATETIME(3)  NOT NULL,
  PRIMARY KEY (flag_key)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '功能开关（本地缓存 30 秒）';
