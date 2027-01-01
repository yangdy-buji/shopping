-- 归属：user（user_address）。收货地址的地图位置（变更 cn-#170，设计 24 页 §6）：买家选填，同城即时配送按它算距离。
ALTER TABLE user_address
  ADD COLUMN longitude DECIMAL(9,6) NULL COMMENT '经度（gcj02）；与 latitude 一起有或一起没有',
  ADD COLUMN latitude  DECIMAL(9,6) NULL COMMENT '纬度（gcj02）';
