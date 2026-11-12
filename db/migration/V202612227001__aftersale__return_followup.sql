-- 归属：aftersale（售后跟进 E28–E30，变更 iteration-5 #711–#713）。只加可空 / 有默认值的列与索引，前向兼容。
-- ① 退货面单购买失败（E28）：失败次数与原因、下次自动重试时间（可重试的承运商临时错误按 5 / 15 分钟退避，aftersale.compensate 扫描）、
--    最终失败时间（不可重试或重试用尽：转客服 RETURN_LABEL_FAILED，条件更新只建一次；买家详情提示可改自寄）。
-- ② 退货在途超时（E29）：in_transit_deadline_at 已过、未签收、未作废的退货不限售后单状态转客服 RETURN_IN_TRANSIT（含首扫即退已退款的单），
--    overdue_case_at 为“已转过”标记，与节点超时 TRANSFER_TO_CS 共用，条件更新保证只转一次。
-- ③ 退货包裹轨迹异常（E30）：履约 ReturnShipmentException 的最近状态（EXCEPTION / RETURN_TO_SENDER）与时间；
--    exception_case_at 为异常转客服（RETURN_EXCEPTION）的标记。
ALTER TABLE return_shipment
  ADD COLUMN label_fail_count   INT          NOT NULL DEFAULT 0 COMMENT '预付面单购买失败次数（成功后清零）',
  ADD COLUMN label_fail_reason  VARCHAR(32)  NULL     COMMENT '最近一次失败原因（履约 LabelFailReason 名；渠道不可用为 PROVIDER_ERROR）',
  ADD COLUMN label_retry_at     DATETIME(3)  NULL     COMMENT '下次自动重试时间（UTC）；空 = 无待重试',
  ADD COLUMN label_failed_at    DATETIME(3)  NULL     COMMENT '最终失败并转客服的时间（UTC）；非空后不再自动购买',
  ADD COLUMN overdue_case_at    DATETIME(3)  NULL     COMMENT '退货在途超时转客服（RETURN_IN_TRANSIT）的时间（UTC）',
  ADD COLUMN track_exception    VARCHAR(24)  NULL     COMMENT '退货包裹最近一次轨迹异常：EXCEPTION / RETURN_TO_SENDER',
  ADD COLUMN track_exception_at DATETIME(3)  NULL     COMMENT '最近一次轨迹异常时间（承运商事件时间，UTC）',
  ADD COLUMN exception_case_at  DATETIME(3)  NULL     COMMENT '轨迹异常转客服（RETURN_EXCEPTION）的时间（UTC）',
  ADD KEY idx_label_retry (label_retry_at);
