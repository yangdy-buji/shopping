-- 归属：trade（trade_order）。同城即时配送的下单快照（变更 cn-#170）：ship_mode = INSTANT 时有值，没有个人信息。
ALTER TABLE trade_order
  ADD COLUMN instant_snapshot JSON NULL COMMENT '即时配送：{"storeId","storeName","distanceMeters","readyAt"}';
