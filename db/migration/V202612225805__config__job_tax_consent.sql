-- 归属：config。切片 G（变更 iteration-5 #525、#531、#532、#538）：政策更新邮件每分钟额度；任务大盘处理量；邮编前缀备用税率；同意层配置（空文案 = 买家站内置文案，版本与现有代码常量相同，默认行为不变）。
ALTER TABLE job_status
  ADD COLUMN processed_today BIGINT NULL COMMENT '今日处理条数；任务没有上报过为 NULL（不是 0）' AFTER max_duration_today_ms,
  ADD COLUMN last_processed BIGINT NULL COMMENT '最近一轮处理条数' AFTER processed_today,
  ADD COLUMN items_failed_today BIGINT NOT NULL DEFAULT 0 COMMENT '今日逐条失败数' AFTER last_processed;

INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('notification.policy-update.batch-per-minute', '200', 'INT', '政策重大变更邮件：每分钟发送上限（SES 放量后可调大，上限 2000）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('tax.fallback.zip-rates', '{}', 'JSON', '备用税率：按邮编前缀 {州: {前缀: 税率百分数}}，同州最长前缀优先，优先于州税率', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('site.consent.banner-enabled', 'true', 'BOOL', '同意层横幅开关（关闭不等于同意：未决定的访客仍按未同意处理）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('site.consent.title', '', 'STRING', '同意层标题（空 = 内置文案）；请在“同意层”页修改，文案版本才会跟着升', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('site.consent.body', '', 'STRING', '同意层正文（空 = 内置文案，纯文本）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('site.consent.text-version', 'cookie-v1', 'STRING', '同意文案版本（写进同意记录）；文案改动时由“同意层”页自动升', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
