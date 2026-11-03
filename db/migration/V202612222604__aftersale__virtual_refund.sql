-- 归属：aftersale（迭代 5 切片 5A：虚拟商品仅退款，变更 iteration-5 #14–#18）。前向兼容：只加可空列与原因字典行。
ALTER TABLE aftersale_item
  ADD COLUMN virtual_uses INT NULL COMMENT '服务券退款次数（虚拟商品；其他行为空）';

-- 虚拟商品原因（买家申请服务券 / 数字凭证仅退款时只展示这些；实物申请不展示）
INSERT INTO aftersale_reason (code, name, applicable_types, applicable_item_types, responsibility, require_evidence, buyer_selectable, sort_no, enabled, created_at, updated_at) VALUES
 ('UNUSED_VOUCHER',  'I no longer need the remaining uses',  '["REFUND_ONLY_SHIPPED"]', '["GOODS"]', 'BUYER',  0, 1, 500, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('CODE_NOT_NEEDED', 'I no longer need this code',           '["REFUND_ONLY_SHIPPED"]', '["GOODS"]', 'BUYER',  0, 1, 510, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('CODE_INVALID',    'The code doesn''t work',               '["REFUND_ONLY_SHIPPED"]', '["GOODS"]', 'SELLER', 0, 1, 520, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('VOUCHER_EXPIRED', 'Voucher expired with uses left',       '["REFUND_ONLY_SHIPPED"]', '["GOODS"]', 'SELLER', 0, 0, 530, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
