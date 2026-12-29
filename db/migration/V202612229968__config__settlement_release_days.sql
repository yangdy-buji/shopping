-- 归属：config。商家货款的可放款时点（资金与结算 §1，变更 iteration-5 #1063）。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
('settlement.release-days', '7', 'INT', '商家货款：签收后多少天可放款（只影响之后签收的订单）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
