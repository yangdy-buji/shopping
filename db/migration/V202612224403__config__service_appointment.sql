-- 归属：config（sys_config）。迭代 6 切片 6A 上门服务配置。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('fulfillment.service.baseline-licenses', 'GENERAL_LIABILITY,WORKERS_COMP', 'STRING', '服务方基础资质（缺一不派）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('fulfillment.service.schedule-remind-after', 'P14D', 'DURATION', '签收后多久仍未预约开始提醒', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('fulfillment.service.schedule-expire-after', 'P60D', 'DURATION', '签收后多久仍未预约自动取消', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('aftersale.service-quality-window', 'P90D', 'DURATION', '完工后可申请安装质量售后的期限', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
