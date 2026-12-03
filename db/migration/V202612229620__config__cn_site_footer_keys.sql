-- 归属：config。中国站设计 §5.4 第 4 条、§5.10（变更 cn-#26）：页脚备案号与客服信息，经买家站点设置接口给前端；缺省为空（美国站不显示），
-- 中国站由 site-init 按 shop.site-init.sys-config 写入。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('site.icp-no', '', 'STRING', 'ICP 备案号（中国站页脚显示并链接到工信部备案系统；空 = 不显示）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('site.psb-no', '', 'STRING', '公安备案号（中国站页脚显示；空 = 不显示）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('site.service.phone', '', 'STRING', '客服电话（空 = 不显示）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('site.service.hours', '', 'STRING', '客服服务时间，如 每天 9:00–21:00（空 = 不显示）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
