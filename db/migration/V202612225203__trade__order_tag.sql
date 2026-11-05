-- 归属：trade。功能收尾 C（变更 iteration-5 #356）：专题“模型扩展与打标”§5 下单后追加的订单标。
CREATE TABLE order_tag (
  id           BIGINT        NOT NULL PRIMARY KEY,
  entity_type  VARCHAR(16)   NOT NULL COMMENT 'PARENT_ORDER / ORDER / ORDER_ITEM',
  entity_no    VARCHAR(32)   NOT NULL COMMENT '父单号 / 子单号 / 订单行 id 字符串',
  tag_code     VARCHAR(96)   NOT NULL,
  value        VARCHAR(512)  NOT NULL DEFAULT '',
  source       VARCHAR(16)   NOT NULL COMMENT 'OPS / SELLER / SYSTEM / RULE',
  source_ref   VARCHAR(64)   NOT NULL DEFAULT '',
  status       VARCHAR(16)   NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE / REVOKED',
  revoked_by   BIGINT        NULL,
  revoked_at   DATETIME(3)   NULL,
  created_by   BIGINT        NOT NULL,
  created_at   DATETIME(3)   NOT NULL,
  updated_at   DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_order_tag (entity_type, entity_no, tag_code),
  KEY idx_tag (tag_code, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '下单后追加的订单标签；下单快照在 order_item 上，不在此表';
