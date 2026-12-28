-- 归属：fulfillment（pickup_order）。截单后买家不能自己取消（用户 2026-12-28 同意，变更 cn-#148）：预计备好日前一天的截单时刻，建单时算好；门店没设截单时间为空。
ALTER TABLE pickup_order
  ADD COLUMN cancel_until DATETIME(3) NULL COMMENT '买家可以自己取消到这个时刻（UTC），为空不限';
