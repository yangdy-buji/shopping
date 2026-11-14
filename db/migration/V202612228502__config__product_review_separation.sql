-- 归属：config（sys_config）。产品审核须另一人（变更 iteration-5 #778）：默认关闭（小团队可本人提交本人审核），上线前在“参数与功能开关”打开，
-- 与价格护栏“需审批”一起作为上线前配置（docs/handoff.md 三节）。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('product.review.require-different-reviewer', 'false', 'BOOL', '商品审核：后台员工提交的新产品与修改建议须由另一名员工审核通过（开启后提交人不能通过自己的提交；驳回与发品协议提交不受限）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
