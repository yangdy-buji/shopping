-- 归属：config（feature_flag）。平台 SPI 计划 S7 直发成本入账（设计变更 platform-spi #897–#903）。
-- 缺省关闭：结算只把直发采购单实付、直发包裹出库与索赔结果写进暂存表，不出凭证；打开后实时出凭证，打开前的暂存由
-- 后台补记接口 POST /api/admin/v1/settlement/dropship-costs/backfill 补出。上线前打开（docs/handoff.md「上线前配置」）。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('settlement.dropship-cost', 0, NULL, '直发成本入账：包裹出库且采购单实付已到时出凭证（借 DROPSHIP_COGS，贷 SUPPLIER_PREPAID / PURCHASE_PAYABLE），索赔退款冲减；关闭时只暂存', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
