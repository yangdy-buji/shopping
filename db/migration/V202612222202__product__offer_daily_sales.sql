-- 每日净销量（phase1-closeout A16，iteration-4 #338；价格模型“划线价证据”与管理后台 #21 依赖 price_daily.units_sold）。
-- 订阅交易 OrderPaid（商品行按付款业务日 + 数量）与售后 AftersaleRefunded（商品行按退款业务日 − 数量，不低于 0）；
-- 业务日按 America/Los_Angeles。price_daily 生成时读本表，事件晚到时同步回写当天 price_daily.units_sold。
CREATE TABLE offer_daily_sales (
  offer_id    BIGINT        NOT NULL,
  biz_date    DATE          NOT NULL,
  units_sold  DECIMAL(18,3) NOT NULL DEFAULT 0,
  updated_at  DATETIME(3)   NOT NULL,
  PRIMARY KEY (offer_id, biz_date)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '商品每日净销量（付款 − 退款）';
