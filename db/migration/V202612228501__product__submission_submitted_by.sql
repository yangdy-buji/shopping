-- 归属：product（product_submission）。产品提交记录后台员工提交人（变更 iteration-5 #778）：开启“审核须另一人”时，提交人不能审核通过自己的提交。
-- 发品协议（Agent）与存量提交为空，不受限。只加列，前向兼容。
ALTER TABLE product_submission
  ADD COLUMN submitted_by BIGINT NULL COMMENT '后台员工提交时的员工账号；发品协议等为空' AFTER listing_submission_no;
