-- 平台 SPI 计划 AGW（接入动作网关，设计变更 platform-spi #536 起）：选品与引流动作在 self.vsmall.2c 上的起始级别与限额。
-- id 按 modules/agent/CLAUDE.md 预留：2 listing.publish、3 listing.delist、4 listing.retitle、5 post.publish；新增 6 post.resume、7 post.variant.retry。
-- 限额由原 sys_config 转写（selection.listing.per-day = 3、selection.listing.max-stock-cap = 50、selection.review.retitle-per-week = 1，
-- dev / staging 均为缺省值）；对应 sys_config 由 V202612229397__config__ 删除。
-- INSERT IGNORE：管理员已在后台配过的策略（唯一键 action_code + biz_code）不覆盖（表归属检查会把 ON DUPLICATE KEY UPDATE 的列名当成表名）。
INSERT IGNORE INTO agt_action_policy (id, action_code, biz_code, level, limits, shadow, changed_by, changed_at, version, created_at) VALUES
(2, 'listing.publish', 'self.vsmall.2c', 'L1', JSON_OBJECT('perDay', 3, 'maxStockCap', 50), 0, 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3)),
(3, 'listing.delist', 'self.vsmall.2c', 'L1', JSON_OBJECT(), 0, 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3)),
(4, 'listing.retitle', 'self.vsmall.2c', 'L1', JSON_OBJECT('perProductPerWeek', 1), 0, 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3)),
(5, 'post.publish', 'self.vsmall.2c', 'L1', JSON_OBJECT(), 0, 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3)),
(6, 'post.resume', 'self.vsmall.2c', 'L1', JSON_OBJECT(), 0, 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3)),
(7, 'post.variant.retry', 'self.vsmall.2c', 'L0', JSON_OBJECT(), 0, 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3));
