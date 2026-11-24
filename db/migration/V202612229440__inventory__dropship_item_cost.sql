-- 归属：inventory。直发采购货款单价（平台 SPI S11，设计变更 platform-spi #922、#923）：供应商虚拟仓出库不记库存成本，买家把直发商品退到平台仓、
-- 验收可售时按本表计价（不含发给买家的运费）。来源 SupplierCostIncurred，同一 (发货单, 订单行) 只留最近受理的采购单；虚拟仓自身仍不记库存价值。
CREATE TABLE dropship_item_cost (
  id           BIGINT        NOT NULL PRIMARY KEY,
  delivery_no  VARCHAR(32)   NOT NULL COMMENT '发货单号（履约）',
  item_id      BIGINT        NOT NULL COMMENT '订单行',
  order_no     VARCHAR(32)   NOT NULL COMMENT '子单号',
  offer_id     BIGINT        NOT NULL,
  po_no        VARCHAR(40)   NOT NULL COMMENT '采购单号（供应链）',
  quantity     DECIMAL(18,4) NOT NULL COMMENT '平台件数',
  unit_cost    DECIMAL(18,4) NOT NULL COMMENT '平台每件货款（不含运费、税与其他费用）',
  currency     CHAR(3)       NOT NULL,
  occurred_at  DATETIME(3)   NOT NULL COMMENT '采购单受理时间；乱序到达时只认较新的',
  created_at   DATETIME(3)   NOT NULL,
  updated_at   DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_delivery_item (delivery_no, item_id),
  KEY idx_order_item (order_no, item_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '直发订单行的采购货款单价（S11）';
