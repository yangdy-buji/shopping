-- 归属：config。迭代 3 切片 4 的运行参数（交易“订单完成判定”“付款后取消”“改地址”；资金与结算 §5；用户决定 #2）。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
('settlement.revenue-recognition-point', 'SHIPPED', 'STRING',
 '自营收入确认时点：SHIPPED（发货时，默认）/ DELIVERED（签收时）；每张子单在首个发货或签收事件到达时锁定', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('trade.auto-complete.promise-buffer', 'P7D', 'DURATION', '无签收轨迹时：承诺送达上限 + 缓冲后自动完成（T1）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('trade.auto-complete.no-promise', 'P10D', 'DURATION', '没有承诺送达范围时：发货时间 + 该时长作为完成截止', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('trade.auto-complete.after-delivered', 'P7D', 'DURATION', '全部签收后自动完成的等待期（T2）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('trade.auto-complete.after-resume', 'P3D', 'DURATION', '全部暂停解除后至少再等待（T4）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('trade.cancel.cooling-period', 'PT30M', 'DURATION', '付款后冷静期：期内一键取消（免审），之后为申请取消', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('trade.address-change.max', '2', 'INT', '每个父单付款后最多改地址次数', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
