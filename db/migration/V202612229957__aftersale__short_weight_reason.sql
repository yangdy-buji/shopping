-- 归属：aftersale（aftersale_reason）。自提果蔬实际偏轻，店员退差价（用户 2026-12-28 决定，变更 cn-#144）；买家不能自选。
INSERT INTO aftersale_reason (code, name, applicable_types, applicable_item_types, responsibility, require_evidence, buyer_selectable, sort_no, enabled, created_at, updated_at) VALUES
 ('SHORT_WEIGHT', 'Weighed less than ordered', '["REFUND_ONLY_SHIPPED"]', '["GOODS"]', 'SELLER', 0, 0, 290, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
