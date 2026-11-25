-- 归属：user（data_inventory）。B2B 采购商页（b2b-#37）：公司的规模备注由后台填写，登记进个人数据清单（匿名化时清）。
UPDATE data_inventory SET field_name = 'name,market,website,scale_note,dedup_key' WHERE id = 5902 AND table_name = 'b2b_company';
