-- 归属：config（sys_config）。B2B 贸易站（设计 22-B2B 贸易站 §7.7，b2b-#38）：同一来源 IP 每个 UTC 日的 AI 轮数上限。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('chat.ai.ip-daily', '200', 'INT', '同一来源 IP 每个 UTC 日的 AI 接待轮数上限（跨访客、跨会话；IPv6 按 /64），超过转人工或留言；0 = 不限', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
