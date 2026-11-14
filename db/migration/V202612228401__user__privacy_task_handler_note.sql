-- 隐私请求任务的人工处理备注（变更 iteration-5 #770）：后台“标记结果”填写的说明只给内部看，不再写进 retained_reason
-- （retained_reason 会汇总进给买家的完成通知，只放各模块回执里的法定留存说明）。只加列，前向兼容。
ALTER TABLE privacy_task
  ADD COLUMN handler_note VARCHAR(255) NULL COMMENT '运营人工标记时的内部备注（不进入给买家的通知）' AFTER retained_reason;
