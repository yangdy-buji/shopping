-- 切片 4（搜索）：offer 首次上架时间，供搜索新品排序（搜索与导购 first_on_shelf_time）。
-- on_shelf_at 每次上架都会刷新（后台列表展示最近上架时间），因此另加一列，只在为空时写入。
-- 前向兼容：新增可空列；存量按当前 on_shelf_at 回填（历史首次上架时间已不可考）。
ALTER TABLE offer ADD COLUMN first_on_shelf_at DATETIME(3) NULL COMMENT '首次上架时间（UTC），再次上架不变' AFTER on_shelf_at;

UPDATE offer SET first_on_shelf_at = on_shelf_at WHERE on_shelf_at IS NOT NULL AND first_on_shelf_at IS NULL;
