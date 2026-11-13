-- 归属：config。UAT 复核（变更 iteration-5 #763）：备用税率表缺可配送的属地，PR 地址可保存、标准配送可达，
-- 但 Stripe Tax 不可用（或未开启）时 FallbackTaxCalculator 找不到税率 → CHANNEL_TAX_UNAVAILABLE，PR 买家无法结算。
-- 按主流做法补属地：PR 销售与使用税 IVU 11.5%（10.5% 属地 + 1% 市级统一，与 CA 7.25 同为含统一地方部分的口径）；
-- GU、VI 无销售税按 0。APO / FPO（AA / AE / AP）一期不配送、结算拦截，不补。待税务确认（与原表同口径）。
-- 只补缺失的键：已有键（运营热调过的值）以现值为准；按文本追加，保留原有紧凑格式（运营与测试按文本编辑该值）。
UPDATE sys_config
   SET config_value = CONCAT(LEFT(TRIM(config_value), CHAR_LENGTH(TRIM(config_value)) - 1),
                             IF(TRIM(config_value) = '{}', '', ','), '"PR":"11.50"}'),
       version = version + 1,
       updated_at = UTC_TIMESTAMP(3)
 WHERE config_key = 'tax.fallback.state-rates'
   AND JSON_VALID(config_value)
   AND NOT JSON_CONTAINS_PATH(config_value, 'one', '$.PR');
UPDATE sys_config
   SET config_value = CONCAT(LEFT(TRIM(config_value), CHAR_LENGTH(TRIM(config_value)) - 1),
                             IF(TRIM(config_value) = '{}', '', ','), '"GU":"0"}'),
       version = version + 1,
       updated_at = UTC_TIMESTAMP(3)
 WHERE config_key = 'tax.fallback.state-rates'
   AND JSON_VALID(config_value)
   AND NOT JSON_CONTAINS_PATH(config_value, 'one', '$.GU');
UPDATE sys_config
   SET config_value = CONCAT(LEFT(TRIM(config_value), CHAR_LENGTH(TRIM(config_value)) - 1),
                             IF(TRIM(config_value) = '{}', '', ','), '"VI":"0"}'),
       version = version + 1,
       updated_at = UTC_TIMESTAMP(3)
 WHERE config_key = 'tax.fallback.state-rates'
   AND JSON_VALID(config_value)
   AND NOT JSON_CONTAINS_PATH(config_value, 'one', '$.VI');
