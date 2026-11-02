-- 归属：config（迭代 4 上线前收尾 A，设计变更 iteration-4 #123）。
-- 强制退款双人复核阈值：同一订单强制退款累计（含本次）严格大于该金额时须另一名员工复核（专题 10 §4、支付“资金操作复核”：超过 $500）。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at)
VALUES ('aftersale.force-refund-review-threshold', '500.00', 'STRING',
        '强制退款双人复核阈值（USD）：同一订单强制退款累计（含本次）超过该金额须另一名有 aftersale:force_refund 的员工复核',
        0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
