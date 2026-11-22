-- 归属：config（feature_flag、sys_config）。平台 SPI 计划 S9 索赔与资金对账（设计变更 platform-spi #904–#909）：开关默认关闭，参数给出缺省值。
-- supply.claim.submit-within 缺省 P30D：CJ 实际索赔时限须登录 CJ 政策页确认（待 CJ 账号到位，wave4 S9-3）；运营作业标准为售后完成后 7 天内提交。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('supply.claims', 0, NULL, '供应商索赔：后台提交、跟踪同步（supply.claim-sync）与截止提醒（supply.claim-deadline）；关闭时只保留 S6 的草稿', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('supply.wallet-recon', 0, NULL, '供应商余额流水同步（supply.wallet-statement）、对账与水位告警（supply.wallet-watermark）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
('supply.claim.submit-within', 'P30D', 'DURATION', '索赔提交截止 = 草稿建立（售后完成）+ 本值；距截止不足 5 天开 CLAIM_DEADLINE 工单。CJ 实际时限待登录政策页确认', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('supply.wallet.low-days', '3', 'INT', '余额水位 = 近 7 天日均采购扣款 × 本值；低于水位开 WALLET_LOW 工单', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('supply.wallet.idle-alert-days', '7', 'INT', '连续本值天数没有采购扣款开 WALLET_IDLE 工单（CJ 账号 30 天无交易会被停用）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
