-- 归属：user。买家资产（用户、商家与权限“买家资产模块”；波次 3 切片 U1，变更 iteration-5 #200–#219）。
-- favorite、browse_history、stock_alert 字段同设计 DDL；stock_alert_wave 是到货通知的分批游标（设计“按订阅顺序分批”，#203）。
-- data_inventory id 段 4501–4509 归切片 U1。
CREATE TABLE favorite (
  buyer_id    BIGINT       NOT NULL,
  product_id  BIGINT       NOT NULL,
  created_at  DATETIME(3)  NOT NULL,
  PRIMARY KEY (buyer_id, product_id),
  KEY idx_buyer_time (buyer_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '收藏';

CREATE TABLE browse_history (
  buyer_id   BIGINT       NOT NULL,
  product_id BIGINT       NOT NULL,
  viewed_at  DATETIME(3)  NOT NULL,
  PRIMARY KEY (buyer_id, product_id),
  KEY idx_buyer_viewed (buyer_id, viewed_at),
  KEY idx_viewed (viewed_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '最近浏览；重复浏览只更新 viewed_at，定时清理 90 天以前及超过 200 条的部分';

CREATE TABLE stock_alert (
  id             BIGINT       NOT NULL PRIMARY KEY,
  buyer_id       BIGINT       NOT NULL,
  offer_id       BIGINT       NOT NULL COMMENT '按 offer 订阅，与库存 StockChanged 对齐',
  product_id     BIGINT       NOT NULL COMMENT '冗余，便于展示',
  channel        VARCHAR(16)  NOT NULL DEFAULT 'EMAIL',
  status         VARCHAR(16)  NOT NULL COMMENT 'WAITING / NOTIFIED / CANCELLED / EXPIRED',
  subscribed_at  DATETIME(3)  NOT NULL,
  notified_at    DATETIME(3)  NULL,
  expires_at     DATETIME(3)  NOT NULL COMMENT '订阅后 90 天',
  version        INT          NOT NULL DEFAULT 0,
  UNIQUE KEY uk_buyer_offer (buyer_id, offer_id),
  KEY idx_offer_waiting (offer_id, status, subscribed_at),
  KEY idx_buyer_status (buyer_id, status, subscribed_at),
  KEY idx_status_expires (status, expires_at),
  KEY idx_subscribed (subscribed_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '到货通知；重新订阅复用同一行';

CREATE TABLE stock_alert_wave (
  offer_id       BIGINT       NOT NULL PRIMARY KEY,
  product_id     BIGINT       NOT NULL,
  in_stock       TINYINT      NOT NULL COMMENT '最近一次 StockChanged（按 last_event_at 防乱序）',
  pending        TINYINT      NOT NULL COMMENT '还有订阅等着发',
  last_event_at  DATETIME(3)  NOT NULL,
  updated_at     DATETIME(3)  NOT NULL,
  KEY idx_pending (in_stock, pending),
  KEY idx_updated (updated_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '到货通知分批游标：只为有人等待的 offer 建行；无个人信息';

INSERT IGNORE INTO data_inventory (id, module, table_name, field_name, category, is_sensitive, retention, deletion_method, legal_hold_applicable, handler, retained_reason, created_at) VALUES
  (4501, 'user', 'favorite', 'buyer_id,product_id,created_at', 'BEHAVIOR', 0, 'until removed or account closure', 'DELETE', 1, 'user', NULL, UTC_TIMESTAMP(3)),
  (4502, 'user', 'browse_history', 'buyer_id,product_id,viewed_at', 'BEHAVIOR', 0, '90 days, latest 200 per buyer', 'DELETE', 1, 'user', NULL, UTC_TIMESTAMP(3)),
  (4503, 'user', 'stock_alert', 'buyer_id,offer_id,product_id,channel,status,subscribed_at,notified_at,expires_at', 'BEHAVIOR', 0, '1 year after subscribing', 'DELETE', 1, 'user', NULL, UTC_TIMESTAMP(3));
