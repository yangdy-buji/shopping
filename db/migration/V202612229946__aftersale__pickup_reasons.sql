-- 归属：aftersale（aftersale_reason）。门店自提的系统退款原因（变更 cn-#144）：到期未取、无法备货。
INSERT INTO aftersale_reason (code, name, applicable_types, applicable_item_types, responsibility, require_evidence, buyer_selectable, sort_no, enabled, created_at, updated_at) VALUES
 ('PICKUP_EXPIRED',     'Order wasn''t picked up in time',  '["REFUND_ONLY_UNSHIPPED"]', '["GOODS","GIFT","SERVICE"]', 'BUYER',  0, 0, 270, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('PICKUP_UNAVAILABLE', 'Store couldn''t prepare the order', '["REFUND_ONLY_UNSHIPPED"]', '["GOODS","GIFT","SERVICE"]', 'SELLER', 0, 0, 280, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
