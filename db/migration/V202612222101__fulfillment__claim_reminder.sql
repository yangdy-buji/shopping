-- 归属：fulfillment（一期收尾切片 O，变更 iteration-4 #381）。承运商理赔截止提醒（fulfillment.claim-deadline）：
-- 截止前 7 天提醒客服在 EasyPost 后台提交理赔，每个包裹只提醒一次。只加可空列与索引，前向兼容。
ALTER TABLE package
  ADD COLUMN claim_reminded_at DATETIME(3) NULL COMMENT '理赔截止提醒时间（UTC）；非空 = 已提醒',
  ADD KEY idx_claim_deadline (claim_deadline_at);
