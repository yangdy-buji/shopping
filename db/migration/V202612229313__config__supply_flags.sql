-- 归属：config（feature_flag、sys_config）。平台 SPI 计划 S3 供应链核心（设计变更 platform-spi #320–#349）：开关默认关闭，参数给出缺省值。
-- supply.enabled 是总开关：关闭时供应链的定时任务全部跳过、Webhook 入口返回 404；supply.po.submit 只管采购单提交循环；
-- supply.sync 只管库存与成本同步（收件箱里的库存、成本、下架报文与定时拉取）。上线前打开的顺序见 docs/handoff.md「上线前配置」。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('supply.enabled', 0, NULL, '供应链总开关：关闭时供应链定时任务全部跳过、Webhook 入口 /webhooks/supply/… 返回 404', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('supply.po.submit', 0, NULL, '采购单提交循环（supply.po-submit）：关闭时采购单停在待提交，不调用供应商', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('supply.sync', 0, NULL, '供应商库存与成本同步：关闭时收件箱的库存、成本、下架报文只记录不处理，定时拉取跳过', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
('supply.po.max-overrun', '0.05', 'DECIMAL', '采购单可接受总额 = 预期总额 ×（1 + 本值）；供应商应付超过即开工单 PRICE_ABOVE_MAX、不付款', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('supply.cost.pause-threshold', '0.05', 'DECIMAL', '货源成本涨幅超过本值时发 SupplierCostChanged(paused = true)', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('supply.webhook.stale-after', 'PT6H', 'DURATION', 'Webhook 主题超过本时长未收到报文即重新登记回调并告警（supply.webhook-health）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('supply.po.retry-max-backoff', 'PT1H', 'DURATION', '采购单提交遇到可重试错误时的指数退避上限', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
