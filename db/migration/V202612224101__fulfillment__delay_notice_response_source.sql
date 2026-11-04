-- 归属：fulfillment（迭代 6 切片 6C，变更 iteration-5 #173）。FTC 延迟通知回复的来源，留作合规证据。只加可空列，前向兼容。
ALTER TABLE delivery_delay_notice
  ADD COLUMN response_source VARCHAR(16) NULL COMMENT 'BUYER_LOGIN / EMAIL_LINK / SYSTEM；未回复为空' AFTER responded_at;
