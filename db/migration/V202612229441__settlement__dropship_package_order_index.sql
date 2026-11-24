-- 归属：settlement。直发退货冲回（平台 SPI S11，设计变更 platform-spi #926）按子单查已确认成本的包裹。
ALTER TABLE ledger_dropship_package ADD INDEX idx_order (order_no);
