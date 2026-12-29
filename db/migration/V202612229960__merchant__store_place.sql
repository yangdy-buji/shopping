-- 归属：merchant（store）。门店地图位置与照片（用户 2026-12-29 同意，变更 cn-#151）：结算页、订单页的导航与小地图用。
ALTER TABLE store
  ADD COLUMN longitude DECIMAL(9,6) NULL COMMENT '经度（gcj02，高德 / 腾讯同一坐标系）；与 latitude 一起有或一起没有',
  ADD COLUMN latitude  DECIMAL(9,6) NULL COMMENT '纬度（gcj02）',
  ADD COLUMN photos    JSON         NULL COMMENT '门店照片的对象 key，最多 3 张，第一张是门头照';
