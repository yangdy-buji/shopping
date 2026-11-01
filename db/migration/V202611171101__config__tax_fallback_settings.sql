-- 归属：config（运行参数与功能开关）。税务渠道 channel-tax 只经 SysConfig / FeatureFlags 接口读取。
-- 迭代 2 决定 #2：Stripe Tax 不可用时按州基础销售税率降级计税，表放运行参数可热调；降级订单打标，事后用 Stripe Tax 重算对账。
--
-- 州基础税率：各州州级（state-level）销售税率百分数，不含县市等地方税，因此估算通常低于实际（差额由平台承担）。
-- 数据口径：截至 2026-01-01 的公开州级税率（Tax Foundation “State and Local Sales Tax Rates, 2026” 州级一栏）；
-- CA 7.25 含全州统一的 1% 地方部分、UT 6.10 与 VA 5.30 含全州统一的地方部分；AK、DE、MT、NH、OR 无州销售税以 0 列出
-- （不在表中的州视为无法估算 → CHANNEL_TAX_UNAVAILABLE）。待税务确认（迭代 2 设计变更 #53）。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
('tax.fallback.state-rates',
 '{"AL":"4.00","AK":"0","AZ":"5.60","AR":"6.50","CA":"7.25","CO":"2.90","CT":"6.35","DE":"0","DC":"6.00","FL":"6.00","GA":"4.00","HI":"4.00","ID":"6.00","IL":"6.25","IN":"7.00","IA":"6.00","KS":"6.50","KY":"6.00","LA":"5.00","ME":"5.50","MD":"6.00","MA":"6.25","MI":"6.00","MN":"6.875","MS":"7.00","MO":"4.225","MT":"0","NE":"5.50","NV":"6.85","NH":"0","NJ":"6.625","NM":"4.875","NY":"4.00","NC":"4.75","ND":"5.00","OH":"5.75","OK":"4.50","OR":"0","PA":"6.00","RI":"7.00","SC":"6.00","SD":"4.20","TN":"7.00","TX":"6.25","UT":"6.10","VT":"6.00","VA":"5.30","WA":"6.50","WV":"6.00","WI":"5.00","WY":"4.00"}',
 'JSON', '备用税率：州代码 → 州基础销售税率百分数（不含地方税；Stripe Tax 不可用时估算并打标）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
-- 运费随商品计税的州（单列运费时通常计税的州，近似口径，待税务确认）；不在列表中的州降级估算时运费不计税
('tax.fallback.freight-taxable-states',
 'AR,CT,DC,GA,HI,IL,IN,KS,KY,MI,MN,MS,NE,NJ,NM,NY,NC,ND,OH,PA,RI,SC,SD,TN,TX,VT,WA,WV,WI',
 'STRING', '备用税率：运费随商品计税的州（逗号分隔）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('tax.fallback.nontaxable-tax-codes', 'txcd_00000000',
 'STRING', '备用税率：估算时视为免税的商品税码（逗号分隔）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('tax.fallback.enabled', 'true',
 'BOOL', 'Stripe Tax 不可用时是否按备用税率估算（false 则计价失败 CHANNEL_TAX_UNAVAILABLE）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
-- 州规定费用（REGULATORY_FEE）：设计只点名科罗拉多、明尼苏达零售配送费，金额与口径待税务确认（变更 #54）。
-- CO：含至少一件应税商品的机动车配送零售，每笔零售收一次（2025-07-01 起 0.29）；MN：应税商品满 100 美元的零售配送收 0.50（2024-07-01 起）。
('tax.regulatory-fee.rules',
 '[{"code":"CO_RETAIL_DELIVERY_FEE","state":"CO","amount":"0.29","scope":"ORDER","minTaxableAmount":"0.01","effectiveFrom":"2025-07-01"},{"code":"MN_RETAIL_DELIVERY_FEE","state":"MN","amount":"0.50","scope":"ORDER","minTaxableAmount":"100.00","effectiveFrom":"2024-07-01"}]',
 'JSON', '州规定费用规则：code / state / amount / scope(ORDER|SHIPMENT) / minTaxableAmount / effectiveFrom / effectiveTo', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

-- 是否调用 Stripe Tax：默认关闭（stripe-mock 与无测试 key 的环境走降级估算）；用户提供开启 Stripe Tax 的测试 key 后打开
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('tax.stripe', 0, NULL, '计价调用 Stripe Tax（关闭或密钥未配置时按备用税率估算并打标）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
