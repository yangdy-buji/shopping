-- 生产数据初始化：运行参数（sys_config，owner config）与功能开关（feature_flag，owner config）的生产默认值。
-- 幂等：INSERT IGNORE（主键 config_key / flag_key），已存在的键一律不覆盖（运营在管理后台调过的值保留）；执行后脚本打印实际值供核对。
-- 不含任何密钥（密钥只在 Secrets Manager / 仓库外的 secrets 文件）。与环境无关：任意 MySQL 客户端执行，
--   scripts/ops/init-data.py --config-sql 经 docker exec 执行（compose 部署），或 mysql -h … shop < deploy/init/config.sql。
-- 说明见 docs/runbook/data-init.md。迁移已建的键（tax.*、trade.* 等）这里只列需要在生产明确取值的，其余沿用迁移默认值。

-- 功能开关 ---------------------------------------------------------------------------------------------
-- Stripe Tax：生产在财务完成 Stripe Tax 开通与各州登记后开启（一期实施计划外部依赖 12/18）；开启前按州基础税率估算并打标
INSERT IGNORE INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at)
VALUES ('tax.stripe', 0, NULL, 'Call Stripe Tax (off = fallback state base rates, orders flagged tax_estimated)', 0, 0,
        UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
-- 法律与政策页面（site.legal-pages）：迁移 V202612217201 已默认开启（变更 iteration-4 #140：先上线、正式上线前 review），这里不再写入，末尾只打印核对。

-- 运行参数 ---------------------------------------------------------------------------------------------
-- GA4 衡量 ID：空 = 关闭（用户决定 #5；同意前不加载）
INSERT IGNORE INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at)
VALUES ('web.ga4.measurement-id', '', 'STRING',
        'GA4 measurement ID (G-XXXXXXX); empty = analytics disabled. Loaded only after analytics consent, never on checkout/pay',
        0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
-- 付款时限 trade.pay-timeout：迁移 V202612225102 已带种子 PT15M（变更 iteration-5 #326），这里不再写入；压测或演示临时调短过的环境上线前按末尾打印的值核对。
-- 税务降级：生产保持开启（Stripe Tax 不可用时按备用税率估算，不拒单；非功能与安全基线 §4）
INSERT IGNORE INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at)
VALUES ('tax.fallback.enabled', 'true', 'BOOL', 'Estimate tax by fallback state rates when Stripe Tax is unavailable', 0, 0,
        UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

-- 上线即开的功能开关（handoff 二节“上线前配置”，2026-12-24）：迁移以 0 建行，这里只改从未动过的行（version = 0），
-- 运营在后台调过的（version > 0）一律不改；不涉及第三方、也不依赖律师结论的才放这里。
--   payment.reconcile      渠道日对账（生产部署要求 live 密钥，正式环境即可对账）
--   analytics.shortlink    短链点击计数；analytics.attribution 订单归因；analytics.survey 支付成功页来源问卷（只写自己库）
--   agent.assets / agent.content-guard  素材库与内容红线（帖子、选品一键上架的前提；关着时红线检查不完整）
-- 不在这里开：analytics.touchpoint、analytics.posthog*（等律师）、tax.stripe（等州登记）、改价与发品“须另一人审核”（要有第二名员工，你定）。
UPDATE feature_flag
SET enabled = 1, version = version + 1, updated_at = UTC_TIMESTAMP(3)
WHERE flag_key IN ('payment.reconcile', 'analytics.shortlink', 'analytics.attribution', 'analytics.survey',
                   'agent.assets', 'agent.content-guard')
  AND enabled = 0 AND version = 0;

-- 核对：打印上线相关键的当前值（含已存在而未被本脚本修改的）
SELECT 'feature_flag' AS kind, flag_key AS k, CAST(enabled AS CHAR) AS v FROM feature_flag
WHERE flag_key IN ('tax.stripe', 'site.legal-pages', 'payment.reconcile', 'analytics.shortlink', 'analytics.attribution',
                   'analytics.survey', 'agent.assets', 'agent.content-guard', 'analytics.touchpoint')
UNION ALL
SELECT 'sys_config', config_key, config_value FROM sys_config
WHERE config_key IN ('web.ga4.measurement-id', 'trade.pay-timeout', 'tax.fallback.enabled', 'tax.registered-states',
                     'trade.zero-pay.daily-limit', 'product.review.require-different-reviewer');
