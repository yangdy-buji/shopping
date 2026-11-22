-- 平台 SPI 计划 AGW：选品的三项上限迁到动作策略 limits（V202612229396__agent__），删除 sys_config 旧参数（代码已不再读取）。
DELETE FROM sys_config WHERE config_key IN ('selection.listing.per-day', 'selection.listing.max-stock-cap', 'selection.review.retitle-per-week');
