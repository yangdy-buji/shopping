-- 归属：fulfillment。没有经平台打单的包裹订阅轨迹时用的物流提供方（变更 cn-#126）：切换当前提供方后，轨迹仍向它查。
-- 存量为空，按部署缺省的提供方处理。
ALTER TABLE `package`
  ADD COLUMN tracking_provider VARCHAR(32) NULL COMMENT '手工录运单号与买家自寄包裹订阅轨迹的物流提供方；打单的包裹看 provider';
