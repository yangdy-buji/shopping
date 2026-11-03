-- 归属：report（一期收尾切片 O，变更 iteration-4 #387）。管理后台工作台经营指标（通知与统计 §7；管理后台 #1）。
--   report_daily_seller_category：日 × 商家 × 类目汇总（设计 DDL）；业务日按 America/Los_Angeles。
--     数据来源 OrderPaid（下单与实付）、AftersaleRefunded（退款）；累加幂等用公共 consumed_event（listener_id = report.daily-aggregate），与累加同一事务。
--     口径：gmv = 商品行原价合计（单价 × 数量）；paid_amount = 子单实付 − 税 − 州规定费用（含运费），按各类目商品原价比例分摊、尾差归最大类目；
--     paid_orders / buyers 只记在子单的主类目（原价最高的类目）上，按类目求和即为订单数与买家数，不重复计。
--   report_daily_buyer：buyers 的去重登记（设计为 HyperLogLog 回写；一期量小，用 (业务日, 商家, 买家) 唯一键精确去重，变更 #387）。
CREATE TABLE report_daily_seller_category (
  biz_date        DATE          NOT NULL,
  seller_id       BIGINT        NOT NULL,
  category_id     BIGINT        NOT NULL,
  paid_orders     INT           NOT NULL DEFAULT 0,
  paid_units      DECIMAL(18,3) NOT NULL DEFAULT 0,
  gmv             DECIMAL(18,2) NOT NULL DEFAULT 0 COMMENT '商品原价合计',
  paid_amount     DECIMAL(18,2) NOT NULL DEFAULT 0 COMMENT '实付（含运费，不含税）',
  refund_amount   DECIMAL(18,2) NOT NULL DEFAULT 0,
  buyers          INT           NOT NULL DEFAULT 0,
  currency        CHAR(3)       NOT NULL DEFAULT 'USD',
  updated_at      DATETIME(3)   NOT NULL,
  PRIMARY KEY (biz_date, seller_id, category_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '日 × 商家 × 类目汇总';

CREATE TABLE report_daily_buyer (
  biz_date    DATE        NOT NULL,
  seller_id   BIGINT      NOT NULL,
  user_id     BIGINT      NOT NULL,
  created_at  DATETIME(3) NOT NULL,
  PRIMARY KEY (biz_date, seller_id, user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '经营汇总买家数去重（业务日 × 商家 × 买家）';
