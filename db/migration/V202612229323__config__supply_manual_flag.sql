-- 归属：config（feature_flag）。平台 SPI 计划 S4 人工供应商（设计变更 platform-spi #350–#369）：开关默认关闭。
-- supply.manual 关闭时后台「人工采购单」的录入操作（接单、录入运单号、签收、拒单）返回 SUP_MANUAL_DISABLED；列表照常可看。
-- 采购单的提交仍受 supply.enabled 与 supply.po.submit 控制（人工采购单在提交循环里停在「等待人工」）。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('supply.manual', 0, NULL, '人工供应商录入（后台「供应链 → 人工采购单」的接单、运单号、签收、拒单）：关闭时录入操作被拒，列表照常可看', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
