-- 归属：payment。卡校验结果（变更 iteration-5 #805，用户决定 A1 2026-11-29）：拒付申诉（Visa CE3.0 等）需要的 AVS / CVC / 3DS 结果，
-- 收款成功（以及失败尝试的渠道事件）后由 PostPaymentService 按渠道查询写入；后台支付单详情与拒付详情显示，拒付证据草稿引用。
-- 规范化值：单项校验 MATCH / PARTIAL / NO_MATCH / UNAVAILABLE / UNCHECKED；3DS AUTHENTICATED / ATTEMPTED / FAILED / NOT_PERFORMED。
-- 原始码原样保存便于申诉引用。不存卡号、安全码本身（PCI SAQ A 边界不变）。只加可空列（前向兼容）；历史数据不回填。
-- 写入不改 version 与 updated_at（不与退款等按 version 的条件更新冲突），以 card_checks_at 做乐观并发。
ALTER TABLE pay_transaction
  ADD COLUMN card_checks_charge   VARCHAR(128) NULL COMMENT '卡校验所属的渠道扣款（Stripe charge / PayPal capture）；同一尝试换卡重试时以新扣款为准',
  ADD COLUMN avs_check            VARCHAR(16)  NULL COMMENT '地址校验综合结果',
  ADD COLUMN avs_line1_check      VARCHAR(16)  NULL COMMENT '地址第一行校验',
  ADD COLUMN avs_postal_check     VARCHAR(16)  NULL COMMENT '邮编校验',
  ADD COLUMN avs_raw              VARCHAR(64)  NULL COMMENT 'AVS 原始码（Stripe line1=…;postal=…；PayPal avs_code）',
  ADD COLUMN cvc_check            VARCHAR(16)  NULL COMMENT '安全码校验结果',
  ADD COLUMN cvc_raw              VARCHAR(32)  NULL COMMENT 'CVC 原始码（Stripe cvc_check；PayPal cvv_code）',
  ADD COLUMN three_ds_result      VARCHAR(16)  NULL COMMENT '3DS 结果',
  ADD COLUMN three_ds_liability_shift TINYINT(1) NULL COMMENT '3DS 是否责任转移（Stripe 按 result 推导；PayPal liability_shift = YES）',
  ADD COLUMN three_ds_version     VARCHAR(16)  NULL COMMENT '3DS 协议版本',
  ADD COLUMN three_ds_raw         VARCHAR(128) NULL COMMENT '3DS 原文（result / flow / eci 或 PayPal liability_shift / authentication_status）',
  ADD COLUMN channel_risk_level   VARCHAR(16)  NULL COMMENT '渠道风险等级原文（Stripe outcome.risk_level）',
  ADD COLUMN channel_risk_score   INT          NULL COMMENT '渠道风险分（Stripe outcome.risk_score）',
  ADD COLUMN card_checks_at       DATETIME(3)  NULL COMMENT '卡校验最近写入时间（UTC）';
