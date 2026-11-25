-- 归属：config（sys_config）。B2B 贸易站步 4（设计 22-B2B 贸易站 §7）：AI 接待与翻译的参数。轮数上限与角色预算在 V202612229460。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('chat.ai.quiet-millis', '800', 'INT', '买家停止输入多久后 AI 才开始回答（毫秒，连续消息合并成一轮）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('chat.ai.timeout-seconds', '20', 'INT', '一轮 AI 回答的总时限（秒，含重试与翻译），超过按 AI 不可用处理', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('chat.ai.blocked-terms', '', 'STRING', 'AI 回答里不得出现的词（换行分隔，如供应商名称），在内置词表之外', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('chat.translate.recent', '30', 'INT', '坐席打开或接管会话时补译最近多少条消息', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('chat.translate.timeout-seconds', '8', 'INT', '单条消息翻译的时限（秒），超过按失败标注、显示原文', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
