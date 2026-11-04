-- 归属：user（data_inventory）。通知偏好的个人数据登记（迭代 6 切片 6B，变更 iteration-5 #162）。删除请求由用户模块隐私处理器调用通知模块执行。
-- id 段 4001–4009 归切片 6B；INSERT IGNORE 只插入不存在的行。suppression_list 已登记（id 22，保留哈希）。
INSERT IGNORE INTO data_inventory (id, module, table_name, field_name, category, is_sensitive, retention, deletion_method, legal_hold_applicable, handler, retained_reason, created_at) VALUES
  (4001, 'notification', 'notification_preference', 'recipient_id,category,channel,opted_in', 'CONSENT', 0, 'until account closure', 'DELETE', 1, 'notification', NULL, UTC_TIMESTAMP(3));
