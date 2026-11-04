-- 迭代 6 切片 6A：系统原因“服务未能履约”（工单失败、超期取消、主商品退款联动；买家不可选，不要求凭证）。
-- 责任方 SELLER：服务没做成，买家不承担。
INSERT INTO aftersale_reason (code, name, applicable_types, applicable_item_types, responsibility, require_evidence, buyer_selectable, sort_no, enabled, created_at, updated_at) VALUES
 ('SERVICE_UNFULFILLED', 'Service could not be completed', '["REFUND_ONLY_UNSHIPPED","REFUND_ONLY_SHIPPED"]', '["SERVICE"]', 'SELLER', 0, 0, 330, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
