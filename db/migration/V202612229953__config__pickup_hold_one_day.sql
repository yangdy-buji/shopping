-- 归属：config。自提以果蔬为主，保留到备好后的下一个营业日打烊（用户 2026-12-28，变更 cn-#144）；后台已改过的不动。
UPDATE sys_config SET config_value = '1', description = '备好后保留的营业日数（备好当天不计），过后提醒买家并由店员催领，不退款', updated_at = UTC_TIMESTAMP(3)
 WHERE config_key = 'fulfillment.pickup.hold-days' AND config_value = '7';
