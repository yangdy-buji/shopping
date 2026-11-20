-- 归属：config（feature_flag、sys_config）。平台 SPI 计划 X4（设计变更 platform-spi #660–#679）：上架后复盘与供应维 v2 的开关与参数（开关默认关闭）。
-- 动作网关（N2）合并前，复盘采纳后的下架、改标题主图由人在后台确认即执行；listing.retitle 的 perProductPerWeek 先作为选品参数校验，
-- N2 合并后迁到 agt_action_policy 的 limits。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('selection.review', 0, NULL, '智能选品上架后复盘：第 7、14、30 天（之后每 30 天）生成复盘卡片、AI 建议、采纳后执行，统计 AI 采纳率与命中率；另需 selection.enabled', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('selection.review.return-rate-max', '0.15', 'DECIMAL', '复盘「建议下架」条件：退货率（退货售后单 ÷ 订单）超过该值', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.review.dispute-rate-max', '0.05', 'DECIMAL', '复盘「建议下架」条件：纠纷率（升级平台介入或客服的售后 + 拒付 ÷ 订单）超过该值', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.review.rate-min-orders', '5', 'INT', '复盘：订单数达到该值才按退货率、纠纷率判定下架（样本太少不判）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.review.oos-days-max', '14', 'INT', '复盘「建议下架」条件：货源连续缺货超过该天数', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.review.boost-platforms', 'PINTEREST', 'STRING', '复盘「加推」采纳后生成帖子草稿的目标平台（逗号分隔，growth 的 Platform 名；账号在帖子编辑页选）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.review.retitle-per-week', '1', 'INT', '复盘「调整」改标题 / 主图：每个商品每 7 天最多几次（listing.retitle 限额 perProductPerWeek）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.supplier-history.days', '90', 'INT', '综合分供应维 v2：供应商历史缺货率与纠纷率的统计天数（最长 92）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.supplier-history.min-orders', '10', 'INT', '综合分供应维 v2：供应商近 N 天已提交的采购单数达到该值才计入历史缺货率与纠纷率', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
