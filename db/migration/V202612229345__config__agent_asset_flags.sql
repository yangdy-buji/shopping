-- 归属：config（feature_flag、sys_config）。平台 SPI 计划 G1（设计变更 platform-spi #700–#719）：素材库与内容红线检查的开关与供应商缺省授权。
-- 两个开关默认关闭：agent.assets 关闭时登记照收（货源图片照样入库），引用校验一律「素材库未启用」不可用；
-- agent.content-guard 关闭时内容检查只跑违禁词与功效宣称（与发品一致），不跑内容红线。上线前打开（docs/handoff.md「上线前配置」）。
-- 供应商图片缺省只许站内商品页（待定 G1-2，律师确认前社媒不可用）；逐家放开用 agent.asset.supplier-license.<供应商 id>（同格式）。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('agent.assets', 0, NULL, '公共素材库（G1）：关闭时登记照收，引用校验一律不可用（素材库未启用）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.content-guard', 0, NULL, '内容红线检查（G1）：关闭时只查违禁词与功效宣称，不查产地、认证、虚假紧迫感、伪造评价、冒充品牌', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
('agent.asset.supplier-default-license', '["SITE"]', 'JSON', '供应商图片登记进素材库时的缺省授权范围（SITE / SOCIAL_ORGANIC / SOCIAL_PAID / FEED）；缺省只许站内，社媒须确认供应商协议后逐家配置 agent.asset.supplier-license.<供应商 id>', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
