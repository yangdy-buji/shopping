-- 归属：user（data_inventory）。B2B 贸易站步 2（设计 22-B2B 贸易站 §5、§6.4）：登记采购商、询盘、商机与报价的个人数据，id 段 5901–5907。
-- handler = b2b：采购商不是零售用户，零售隐私请求不派发给它（PrivacyStore.HANDLER_MODULES 不含），由后台“匿名化联系人”处理；
-- 到期（b2b.retention-months，默认 24 个月）自动匿名化。不写 RETAINED，免得零售买家的删除回执里出现 B2B 的保留说明。只插入不存在的行。
INSERT IGNORE INTO data_inventory (id, module, table_name, field_name, category, is_sensitive, retention, deletion_method, legal_hold_applicable, handler, retained_reason, created_at) VALUES
  (5901, 'b2b', 'b2b_contact', 'email_hash,email_cipher,name_cipher,phone_cipher,market', 'CONTACT', 1, '24 months after last contact', 'ANONYMIZE', 1, 'b2b', NULL, UTC_TIMESTAMP(3)),
  (5902, 'b2b', 'b2b_company', 'name,website,dedup_key', 'COMMERCIAL', 0, '24 months after last contact', 'ANONYMIZE', 1, 'b2b', NULL, UTC_TIMESTAMP(3)),
  (5903, 'b2b', 'b2b_contact_token', 'contact_id,token_hash', 'SECURITY', 0, '7 days after expiry', 'DELETE', 0, 'b2b', NULL, UTC_TIMESTAMP(3)),
  (5904, 'b2b', 'b2b_inquiry', 'message_cipher,product_note_cipher,quantity_note_cipher,contact_diff_cipher,request_fingerprint,source_page,utm', 'COMMUNICATION', 1, '24 months after last contact', 'ANONYMIZE', 1, 'b2b', NULL, UTC_TIMESTAMP(3)),
  (5905, 'b2b', 'b2b_attachment', 'file_name_cipher,object_key,ip_hash', 'COMMUNICATION', 1, '24 months after last contact (24 hours if not attached to an inquiry)', 'DELETE', 1, 'b2b', NULL, UTC_TIMESTAMP(3)),
  (5906, 'b2b', 'b2b_opportunity_event', 'note_cipher', 'COMMUNICATION', 1, '24 months after last contact', 'ANONYMIZE', 1, 'b2b', NULL, UTC_TIMESTAMP(3)),
  (5907, 'b2b', 'b2b_quote', 'contact_id,remark', 'COMMERCIAL', 0, '24 months after last contact', 'ANONYMIZE', 1, 'b2b', NULL, UTC_TIMESTAMP(3));
