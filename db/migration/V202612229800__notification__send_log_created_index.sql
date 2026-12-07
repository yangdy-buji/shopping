-- 全局 review 中优先级（变更 iteration-5 #834）：NotificationRetentionJob 按 created_at 分批删除发送日志，
-- 现有索引都以 address_hash / template_code / recipient 开头，用不上；补单列索引。
ALTER TABLE notification_send_log
  ADD KEY idx_created (created_at);
