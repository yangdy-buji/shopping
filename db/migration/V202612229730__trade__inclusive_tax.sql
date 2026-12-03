-- 归属：trade。价内含税（中国站 §5.8，变更 cn-#10、#37）：订单行与子单记录含在价格里的税额与税率，供发票与报表用；美国站（价外税）为空。只加可空列（前向兼容）。
ALTER TABLE order_item
  ADD COLUMN included_tax_amount DECIMAL(18,2) NULL COMMENT '价内税额（含在 pay_amount 里，不另收）；价外税站点为空',
  ADD COLUMN tax_rate DECIMAL(6,4) NULL COMMENT '价内含税的税率（小数）；价外税站点为空';

ALTER TABLE trade_order
  ADD COLUMN included_freight_tax DECIMAL(18,2) NULL COMMENT '运费的价内税额；价外税站点或没有运费时为空',
  ADD COLUMN freight_tax_rate DECIMAL(6,4) NULL COMMENT '运费的价内税率；价外税站点或没有运费时为空';
