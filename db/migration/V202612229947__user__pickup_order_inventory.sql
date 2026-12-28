-- 归属：user（个人数据清单 data_inventory）。门店自提（变更 cn-#144，设计 24 页 §5.8）：登记自提单。
-- 取货人姓名与手机号只在 delivery_order 加密保存；这里是买家编号、手机后 4 位哈希、取货码密文与店员备注，保留期随发货单。
INSERT IGNORE INTO data_inventory (id, module, table_name, field_name, category, is_sensitive, retention, deletion_method, legal_hold_applicable, handler, retained_reason, created_at) VALUES
  (6005, 'fulfillment', 'pickup_order', 'buyer_id,phone_last4_hash,code_cipher,handed_note', 'COMMERCIAL', 1, '2 years', 'RETAIN', 1, 'RETAINED', 'Shipping records kept for carrier claims and tax (2 years)', UTC_TIMESTAMP(3));
