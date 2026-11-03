-- 归属：config（迭代 5 切片 5A：服务券与数字凭证的可热调参数，变更 iteration-5 #6、#7、#4、#20）。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('fulfillment.voucher.token-ttl', 'PT90S', 'DURATION',
   'Lifetime of a voucher QR redeem token (the buyer page refreshes every 60 seconds)', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('fulfillment.voucher.reverse-window', 'PT10M', 'DURATION',
   'How long a redemption can be reversed at the redemption desk; after that customer service handles it', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('fulfillment.voucher.expiry-remind', 'P7D', 'DURATION',
   'Remind the buyer this long before a voucher expires (once per voucher)', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('fulfillment.virtual.max-retries', '12', 'INT',
   'Automatic retries for a failed voucher or code delivery (e.g. empty code pool) before it goes to the manual queue', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('fulfillment.virtual.retry-backoff', 'PT30M', 'DURATION',
   'Wait between automatic retries of a failed voucher or code delivery', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
