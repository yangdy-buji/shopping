-- 归属：fulfillment。发货打单时通知快递员上门取件（中国站快递鸟 IsNotice = 0，变更 cn-#119）；缺省关闭，仓库按日交接。
ALTER TABLE fulfillment_setting
  ADD COLUMN courier_pickup_enabled TINYINT NOT NULL DEFAULT 0 COMMENT '打单时通知快递员上门取件（中国站）' AFTER show_tracking_before_pickup;
