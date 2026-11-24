-- 归属：b2b。B2B 贸易站步 1 T3：「同时建产品」的幂等键（设计 22-B2B 贸易站 §4.2）。product 域的 saveFamily 不幂等，
-- 重放要先按 request_id 找到首次建的展示内容；参考编号可以改，不能当幂等键用，它的唯一键只兜底。其他方式建的为 NULL。
ALTER TABLE b2b_listing
  ADD COLUMN request_id VARCHAR(64) NULL COMMENT '同时建产品的请求号；其他方式建的为 NULL',
  ADD UNIQUE KEY uk_b2b_listing_request (request_id);
