-- 归属：infra（Spring Modulith 事件发布登记）。
-- Modulith 2.1.2 标记完成用 UPDATE ... WHERE LISTENER_ID = ? AND COMPLETION_DATE IS NULL AND SERIALIZED_EVENT = ?：
-- 只有 completion_date 索引时会锁住全部未完成行及其间隙（REPEATABLE READ 的 next-key lock），与并发发布事件时的 INSERT
-- 形成死锁（监听器增多后在集成测试中复现）。按监听器建索引，使完成更新只锁该监听器的未完成行。前向兼容：只加索引。
ALTER TABLE EVENT_PUBLICATION
  ADD KEY idx_listener_incomplete (listener_id(255), completion_date);
