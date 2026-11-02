-- 归属：infra（Spring Modulith 事件发布登记）。迭代 4 压测发现（docs/perf/iteration-4.md，设计变更 iteration-4 #71）：
-- Modulith 的处理中超时检查（spring.modulith.events.staleness，web 与 worker 每个实例每分钟一次）执行
-- SELECT … FROM EVENT_PUBLICATION WHERE STATUS = ?，没有可用索引时全表扫描；已完成记录保留 7 天且 SERIALIZED_EVENT 为
-- MEDIUMTEXT，日 1 万单时表内约数十万行，每分钟每实例一次全表扫描。按状态建索引。前向兼容：只加索引。
ALTER TABLE EVENT_PUBLICATION
  ADD KEY idx_status (status);
