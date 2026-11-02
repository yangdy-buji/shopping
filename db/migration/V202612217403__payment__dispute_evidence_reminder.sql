-- 归属：payment（支付“拒付”：举证截止前 3 天提醒；变更 iteration-4 #132）。
-- 任务 payment.dispute-evidence-reminder 对截止前 3 天内仍未提交证据的拒付发一次 DisputeEvidenceDue（通知运营），本列记已提醒时间保证只发一次。
ALTER TABLE pay_dispute
  ADD COLUMN evidence_reminded_at DATETIME(3) NULL COMMENT '举证截止提醒已发出的时间（只提醒一次）' AFTER evidence_submitted_at,
  ADD KEY idx_evidence_remind (evidence_reminded_at, evidence_due_by);
