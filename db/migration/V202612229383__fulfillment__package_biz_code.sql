-- 归属：fulfillment。包裹的业务身份（平台 SPI 计划 A9，设计变更 platform-spi #72；SPI 规范“业务身份规范 · 全链路传递”）。
-- 买家自寄、没有预付退货面单的退货包裹 order_no 记售后单号（iteration-5 #53），履约按 order_no 查不到子单履约单，
-- ReturnShipmentScanned / Signed / Exception 的 bizCode 为空（platform-spi #69）。包裹自己存一份身份：
--   出库包裹取所属发货单的 biz_code；预付退货面单取原子单履约单的 biz_code；买家自寄由售后在 TrackReturnCommand 带入原子单身份。
-- 建包裹时写入，之后不变；只存储与传递，不参与任何判定。order_no 语义不变。
-- 默认空串：迁移后、新版本应用上线前由旧版本写入的行为空串（前向兼容），读取方空值时按 order_no 回查履约单（与 A8 相同）。
ALTER TABLE package
  ADD COLUMN biz_code VARCHAR(64) NOT NULL DEFAULT '' COMMENT '包裹所属子单的业务身份编码（如 self.vsmall.2c），建包裹时写入' AFTER order_no;

-- 存量回填（只用本模块的表，不读 trade_order / aftersale_order，禁止跨模块 join）：
-- 1. 出库包裹：biz_no 是发货单号，取发货单上的 biz_code（V202612229030 已回填）。
UPDATE package p
  JOIN delivery_order d ON d.delivery_no = p.biz_no
SET p.biz_code = d.biz_code
WHERE p.biz_code = '' AND p.direction = 'OUTBOUND' AND d.biz_code <> '';

-- 2. 其余包裹（退货面单、带面单时的自寄、拿不到发货单的出库包裹）：order_no 是子单号时取该子单任一履约单的 biz_code
--    （同一子单的履约单取自同一 FulfillCommand，值相同；与 FulfillmentStore.bizCodeOf 同口径取 id 最小的一条）。
UPDATE package p
  JOIN (SELECT order_no, MIN(id) AS id FROM fulfillment_order GROUP BY order_no) m ON m.order_no = p.order_no
  JOIN fulfillment_order f ON f.id = m.id
SET p.biz_code = f.biz_code
WHERE p.biz_code = '' AND f.biz_code <> '';

-- 3. 不回填：买家自寄且没有预付面单的退货包裹（order_no 是售后单号），原子单身份在售后模块的 aftersale_order 上，
--    本模块推算不出；不按 seller_id 硬推（供应商直发等身份会推错）。这些行保持空串，存量的此类在途退货件事件 bizCode 仍为空，
--    售后消费时用自己的 aftersale_order.biz_code，不受影响。
