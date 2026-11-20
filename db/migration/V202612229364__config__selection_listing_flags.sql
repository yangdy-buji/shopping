-- 归属：config（feature_flag、sys_config）。平台 SPI 计划 X3（设计变更 platform-spi #640–#659）：一键上架开关与参数（开关默认关闭）。
-- 动作网关（N2）合并前，listing.publish 的限额（perDay、maxStockCap）先作为选品参数在本模块校验；N2 合并后迁到 agt_action_policy 的 limits。
-- 总控决定 X3-2（用户 2026-11-19）：「审核须另一人」同样作用于发品协议（站内员工提交的，含 Agent 发品与一键上架），更新开关说明。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('selection.listing', 0, NULL, '智能选品一键上架（通过并上架）：关闭时决策只能「观察 / 驳回」，进行中的流程照常续跑；另需 selection.enabled', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('selection.watch-days', '7', 'INT', '选品「观察」多少天后重新出现在今日推荐', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.listing.per-day', '3', 'INT', '每个业务日（洛杉矶）最多「通过并上架」几个（新品上架护栏；N2 合并后改由 listing.publish 动作策略的 perDay）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.listing.max-stock-cap', '50', 'INT', '一键上架的库存上限最大值（件；新品上架护栏 maxStockCap）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.listing.max-auto-retries', '6', 'INT', '一键上架可重试错误的自动重试次数（间隔 5 分钟 × 2^次数），超过后等人在详情页重试', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

UPDATE sys_config
   SET description = '商品审核：后台员工提交的新产品与修改建议须由另一名员工审核通过（开启后提交人不能通过自己的提交）；站内员工经发品协议提交的（站内发品助手、工作台导入、智能选品一键上架）同样受限，开放接口与 MCP 的提交（无员工提交人）与驳回不受限',
       updated_at = UTC_TIMESTAMP(3)
 WHERE config_key = 'product.review.require-different-reviewer';
