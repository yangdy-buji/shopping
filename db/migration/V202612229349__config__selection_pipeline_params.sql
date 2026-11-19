-- 归属：config（feature_flag、sys_config）。平台 SPI 计划 X2（设计变更 platform-spi #616–#639）：选品流水线的开关与参数（开关默认关闭）；
-- 总控决定 X2-3：AI 标准档（STANDARD）改为 Sonnet 5.5（只改仍是旧缺省值的环境；运维已手工改过的不动），补 Sonnet 5.5 单价。
-- 用户决定 X2-4（2026-11-19）：毛利底线 30%、获客成本 3 美元、每日推荐 30 个，均可在后台改。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('selection.pipeline', 0, NULL, '选品流水线（归一聚类、货源匹配、测算打分；任务 selection.pipeline）：关闭时任务跳过；另需 selection.enabled', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('selection.ai-report', 0, NULL, '选品 AI 分析报告（Sonnet + 网页搜索，前 N 名）：关闭时列表照常，报告标「AI 报告未生成」', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('selection.margin.floor', '0.30', 'DECIMAL', '选品毛利率底线（建议价下低于它即淘汰；用户决定 X2-4）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.cost.cac', '3.00', 'DECIMAL', '选品获客成本假设（美元 / 件；用户决定 X2-4）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.cost.payment-fee-rate', '0.029', 'DECIMAL', '选品测算的支付手续费率（Stripe 美国卡标准 2.9%；待定 X2-2）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.cost.payment-fee-fixed', '0.30', 'DECIMAL', '选品测算的每单固定手续费（美元）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.cost.return-reserve-rate', '0.05', 'DECIMAL', '选品测算的退货损耗预留率（按售价）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.price.max-markup', '4.0', 'DECIMAL', '建议价上限：(货源价 + 运费) × 倍数（信号里观察到更低的市场价时取市场价）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.quote.reference-zip', '90001', 'STRING', '运费试算的参考邮编（不是买家地址；发给 AI 只用前 3 位）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.quote.reference-state', 'CA', 'STRING', '运费试算的参考州', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.stock.min', '50', 'INT', '美国仓已验证库存下限（件；低于即淘汰）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.delivery.max-days', '8', 'INT', '平台承诺送达时效（天；没有不超过它的物流方式即淘汰）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.parcel.max-weight-g', '2268', 'INT', '包邮模型的重量上限（克，缺省 5 磅）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.parcel.max-dims-mm', '457x356x254', 'STRING', '包邮模型的尺寸上限（长x宽x高，毫米；缺省 18x14x10 英寸）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.blocked-category-ids', '', 'STRING', '选品禁选的平台类目 id（逗号分隔，含子类目；另有类目的受限类型与需认证标记）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.focus-category-ids', '', 'STRING', '一期重点品类（平台类目 id，逗号分隔，含子类目；空 = 不限；用户待定 X2-4）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.supplier-ids', '', 'STRING', '货源匹配用的供应商 id（逗号分隔；空 = 全部启用中且有目录端口的供应商）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.score.weights', '{"demand":0.20,"growth":0.15,"profit":0.25,"supply":0.15,"competition":0.15,"fit":0.10}', 'JSON', '六维权重（和为 1）；改动即生成新的 score_version，历史分数不重算', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.topics.max-per-day', '30', 'INT', '每天做货源匹配的主题数（按当天热度取前 N）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.match.search-size', '20', 'INT', '每个主题从货源目录取的条数（AI 重排前）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.match.keep', '3', 'INT', '每个主题重排后留下的候选数', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.cluster.mode', 'BATCH', 'STRING', '归一聚类的 AI 调用方式 BATCH（批量接口，五折）/ SYNC（逐条同步）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.cluster.batch-timeout-hours', '6', 'INT', '聚类批次超过几小时未完成就改为同步逐条兜底', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.cluster.chunk-size', '60', 'INT', '每次聚类调用最多放几条信号', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.suppress-days', '30', 'INT', '主题被驳回后多少天内不再进候选', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.report.top-n', '30', 'INT', '综合分前 N 名生成 AI 分析报告', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.report.max-searches', '5', 'INT', '每份 AI 分析报告最多调用几次网页搜索（每千次 10 美元）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.report.reuse-days', '7', 'INT', '同一候选几天内已有报告就只更新数字、不重做', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.recommend.daily-limit', '30', 'INT', '每日推荐数（当日列表最多几个；用户决定 X2-4）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('agent.ai.price.claude-sonnet-5-5.input', '2.00', 'DECIMAL', 'claude-sonnet-5-5 输入单价（美元 / 百万 token）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('agent.ai.price.claude-sonnet-5-5.output', '10.00', 'DECIMAL', 'claude-sonnet-5-5 输出单价（美元 / 百万 token）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('agent.ai.price.claude-sonnet-5-5.cache_read', '0.10', 'DECIMAL', 'claude-sonnet-5-5 缓存读取单价（美元 / 百万 token）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('agent.ai.price.claude-sonnet-5-5.cache_write', '2.50', 'DECIMAL', 'claude-sonnet-5-5 缓存写入单价（5 分钟缓存，美元 / 百万 token）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

UPDATE sys_config
   SET config_value = 'claude-sonnet-5-5',
       description = 'AI 标准档（STANDARD）的模型名（总控决定 X2-3：Sonnet 5.5；复杂分析可显式指定 Opus）',
       version = version + 1,
       updated_at = UTC_TIMESTAMP(3)
 WHERE config_key = 'agent.ai.model.standard'
   AND config_value = 'claude-opus-5-5';
