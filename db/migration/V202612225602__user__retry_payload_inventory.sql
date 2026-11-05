-- 归属：user（data_inventory）。同步发送重发载荷的个人数据登记（变更 iteration-5 #453）。隐私删除时删除该收件人待重投的载荷，隐私回执与注销确认除外（到期自动删除）。
INSERT IGNORE INTO data_inventory (id, module, table_name, field_name, category, is_sensitive, retention, deletion_method, legal_hold_applicable, handler, retained_reason, created_at) VALUES
  (5601, 'notification', 'notification_retry_payload', 'recipient_id,payload_cipher', 'CONTACT', 1, 'until delivered, at most 6 hours (privacy receipts 26 hours)', 'DELETE', 0, 'notification', NULL, UTC_TIMESTAMP(3));
