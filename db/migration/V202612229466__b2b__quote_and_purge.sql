-- 归属：b2b。B2B 贸易站步 2 T7（设计 22-B2B 贸易站 §5.3、§6.4）：报价单价放宽到 4 位小数；报价留发送时的公司名；已引用附件匿名化后的对象删除可重试。
--   unit_price：外贸单价常有 3–4 位小数（如 0.085）；只放宽精度，行小计与总计仍是 2 位。
--   buyer_company：PDF 抬头的公司名，草稿时按联系人当前公司，发送后锁定（PDF 按库里锁定的数据生成，两次下载内容一致）；匿名化清空。
--   b2b_attachment.purge_at：已引用的附件匿名化时置上（同时清文件名），此后读不到；对象删掉后写 deleted_at，没删成的由 b2b.attachment-purge 重试。
ALTER TABLE b2b_quote_line
  MODIFY COLUMN unit_price DECIMAL(18,4) NOT NULL;

ALTER TABLE b2b_quote
  ADD COLUMN buyer_company VARCHAR(160) NULL COMMENT 'PDF 抬头的公司名（发送后锁定；匿名化后为 NULL）' AFTER contact_id;

ALTER TABLE b2b_attachment
  ADD KEY idx_b2b_attachment_purge (purge_at, deleted_at);

ALTER TABLE b2b_opportunity
  ADD KEY idx_b2b_opportunity_first_follow (status, first_followed_at, created_at);
