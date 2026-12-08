-- 归属：config（sys_config）。变更 iteration-5 #842：只增不删的技术表保留天数与每批删除条数登记为运行参数（阈值一律可配置，#820）。
INSERT IGNORE INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('events.consumed.retention-days', '30', 'INT', '监听器消费记录 consumed_event 保留天数（不低于 7）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('events.consumed.purge-batch-size', '5000', 'INT', 'consumed_event 每批删除条数（100–50000）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('payment.channel-event.retention-days', '30', 'INT', '已终结（DONE / IGNORED）渠道事件 channel_event 保留天数（不低于 7）；PENDING、AMOUNT_MISMATCH 不删', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('payment.channel-event.failed-retention-days', '90', 'INT', '重试已用尽的 FAILED 渠道事件保留天数（不低于 7），期间留给运营排查', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('payment.channel-event.purge-batch-size', '5000', 'INT', 'channel_event 每批删除条数（100–50000）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('supply.inbox.retention-days', '30', 'INT', '已处理的供应商入站消息 supply_inbox 保留天数（不低于 7）；RECEIVED 不删', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('supply.inbox.failed-retention-days', '90', 'INT', 'FAILED 的供应商入站消息保留天数（不低于 7），期间可在后台重新入队', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('supply.inbox.purge-batch-size', '1000', 'INT', 'supply_inbox 每批删除条数（100–50000）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
