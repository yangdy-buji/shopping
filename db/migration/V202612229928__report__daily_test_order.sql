-- 归属：report。统一标记第 2 期（变更 iteration-5 #1056）：经营汇总把测试单分开累计，看板缺省不含测试单，可切换为包含。
--   test_order 进主键：同一天同一维度的测试单与普通单是两行。存量行全部为 0；旧版本代码插入不带该列，落默认 0，仍正确（前向兼容）。
ALTER TABLE report_daily_seller_category
  ADD COLUMN test_order TINYINT NOT NULL DEFAULT 0 COMMENT '1 = 测试单' AFTER biz_code,
  DROP PRIMARY KEY,
  ADD PRIMARY KEY (biz_date, seller_id, category_id, biz_code, test_order);

ALTER TABLE report_daily_buyer
  ADD COLUMN test_order TINYINT NOT NULL DEFAULT 0 COMMENT '1 = 测试单' AFTER biz_code,
  DROP PRIMARY KEY,
  ADD PRIMARY KEY (biz_date, seller_id, biz_code, test_order, user_id);
