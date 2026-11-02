-- 归属：infra（Spring Modulith 事件发布登记）。
-- serialized_event 原为 VARCHAR(4000)（Modulith 默认）：多行 + 满减 + 券的订单，OrderPaid 带逐行金额明细（出资方、用途）与行摘要，
-- 序列化后超过 4000 字符，PaySucceeded 推进事务登记 OrderPaid 时 Data truncation 回滚，订单停在待支付且重投同样失败
-- （迭代 3 退出演示全链路测试复现，变更 iteration-3 #140）。改为 MEDIUMTEXT。前向兼容：只放宽列类型，旧版本代码照常读写；
-- Modulith 完成标记的 WHERE SERIALIZED_EVENT = ? 对 TEXT 列同样成立（索引 idx_listener_incomplete 不含该列）。
ALTER TABLE EVENT_PUBLICATION
  MODIFY serialized_event MEDIUMTEXT NOT NULL;
