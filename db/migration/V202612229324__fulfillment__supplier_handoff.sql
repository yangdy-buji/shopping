-- 归属：fulfillment（delivery_order）。平台 SPI 计划 S6（设计变更 platform-spi #370–#389）：直发发货单交给供应链。
-- ship_mode = 'SUPPLIER' 的发货单在冷静期后（auto_label_at）由 fulfillment.supplier-handoff 调 PurchaseOrderApi.createForDelivery 建采购单；
-- supplier_po_no 为空 = 未交接（取消、改址按自营同步处理）；supplier_issue 为供应链回报的异常（缺货、地址不可达、承运商未映射等），待运营处理。
ALTER TABLE delivery_order
  ADD COLUMN supplier_po_no   VARCHAR(40) NULL COMMENT '直发：交接后的采购单号（供应链 supply_purchase_order.po_no，换源后仍记首单号）' AFTER ship_mode,
  ADD COLUMN handoff_at       DATETIME(3) NULL COMMENT '直发：交接时间' AFTER supplier_po_no,
  ADD COLUMN handoff_attempts INT         NOT NULL DEFAULT 0 COMMENT '直发：交接失败次数（超过 5 次告警）' AFTER handoff_at,
  ADD COLUMN supplier_issue   VARCHAR(40) NULL COMMENT '直发：待处理的供应链异常（HANDOFF_FAILED / OUT_OF_STOCK / ADDRESS_UNREACHABLE / CARRIER_UNMAPPED …），处理后置空' AFTER handoff_attempts,
  ADD KEY idx_delivery_ship_mode_due (ship_mode, status, auto_label_at);
