-- 归属：config（sys_config）。全局 review 决定 1（变更 iteration-5 #820，用户 2026-12-07）：阈值一律可配置。
-- 赔付的两个阈值原来写死在代码里，登记为运行参数（值 = 原代码默认值，美国站行为不变）；中国站的人民币值由 site-init 写入。
INSERT IGNORE INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('cs.compensation.goodwill-30d-limit', '100.00', 'DECIMAL', '安抚赔付：同一买家 30 天累计超过此金额时审批升一级（站点币种）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('cs.compensation.max-amount', '10000.00', 'DECIMAL', '单笔赔付金额上限（站点币种）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

-- 这些金额按站点币种读取（cn-#40），说明里的“美元”改为“站点币种”；不动值与版本
UPDATE sys_config SET description = REPLACE(description, '（美元）', '（站点币种）')
 WHERE config_key IN ('aftersale.returnless-threshold', 'aftersale.fast-refund-max', 'aftersale.inr-auto-max',
                      'aftersale.return-label-fee-estimate', 'fulfillment.insurance-threshold',
                      'fulfillment.signature-threshold');
