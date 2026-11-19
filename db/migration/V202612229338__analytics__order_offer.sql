-- 归属：analytics。平台 SPI 计划 X1（设计变更 platform-spi #607，待定 X1-3）：归因时把子单的商品行快照进本表，供选品站内来源按商品读归因订单
-- （ProductTrafficApi.ordersByProduct）。数据来自 OrderPaid.lines（不反查交易），只有商品 id、offer id、标题与数量，不含买家信息。
-- 开关 analytics.attribution 关闭时不归因、也不写本表。
CREATE TABLE ana_order_offer (
  order_no    VARCHAR(32)   NOT NULL COMMENT '子单号',
  item_id     BIGINT        NOT NULL COMMENT '订单行 id',
  offer_id    BIGINT        NOT NULL,
  product_id  BIGINT        NOT NULL,
  title       VARCHAR(255)  NOT NULL DEFAULT '' COMMENT '下单时的商品标题快照',
  quantity    INT           NOT NULL DEFAULT 1,
  paid_at     DATETIME(3)   NOT NULL,
  created_at  DATETIME(3)   NOT NULL,
  PRIMARY KEY (order_no, item_id),
  KEY idx_ana_order_offer_paid (paid_at, product_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '归因订单的商品行快照（平台 SPI X1）';
