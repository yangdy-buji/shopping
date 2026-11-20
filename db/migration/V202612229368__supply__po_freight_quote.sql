-- 归属：supply。平台 SPI 计划 S3c（设计变更 platform-spi #348）：下采购单前向声明 FREIGHT_QUOTE 的接入包预询运费。
-- 询到后 expected_total / max_acceptable_total 改为「货款 + 运费」口径（货款部分 = expected_total − quoted_freight，
-- 货款上限 = max_acceptable_total − max_acceptable_freight）；没有预询（接入包不支持或询价失败）时三列为空，口径同前（只算货款）。
ALTER TABLE supply_purchase_order
  ADD COLUMN shipping_option        VARCHAR(64)   NULL COMMENT '预询价选中的物流方式（作为 preferredShippingOption 传给接入包）',
  ADD COLUMN quoted_freight         DECIMAL(18,2) NULL COMMENT '预询运费（与 currency 同币种）',
  ADD COLUMN max_acceptable_freight DECIMAL(18,2) NULL COMMENT '运费上限 = 预询运费 + max(预询 × supply.po.freight-overrun, supply.po.freight-overrun-min)';
