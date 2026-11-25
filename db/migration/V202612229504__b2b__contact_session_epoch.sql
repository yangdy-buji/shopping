-- 归属：b2b。B2B 贸易站采购商页（设计 22-B2B 贸易站 §5.1，b2b-#37）。
--   session_epoch：更正邮箱时加一，登录会话记下登录时的值，不一致的会话永久失效（只看 status 的话，新邮箱验证后旧会话又会有效）。
--   idx_b2b_inquiry_company：采购商页按公司找询盘。
ALTER TABLE b2b_contact
  ADD COLUMN session_epoch INT NOT NULL DEFAULT 0 COMMENT '会话代次：更正邮箱时加一，之前登录的会话失效';

ALTER TABLE b2b_inquiry
  ADD KEY idx_b2b_inquiry_company (company_id);
