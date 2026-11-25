-- 归属：user（data_inventory）。B2B 贸易站步 3（设计 22-B2B 贸易站 §6.4）：登记聊天的个人数据，id 段 5911–5915。
-- handler = chat：聊天的访客与联系人不是零售用户，零售隐私请求不派发给它，由后台“匿名化联系人”与留存任务处理。只插入不存在的行。
INSERT IGNORE INTO data_inventory (id, module, table_name, field_name, category, is_sensitive, retention, deletion_method, legal_hold_applicable, handler, retained_reason, created_at) VALUES
  (5911, 'chat', 'chat_visitor', 'token_hash,contact_id', 'SECURITY', 0, '90 days after last use', 'DELETE', 0, 'chat', NULL, UTC_TIMESTAMP(3)),
  (5912, 'chat', 'chat_session', 'visitor_id,contact_id,page,listing_slug,list_slugs', 'COMMUNICATION', 0, '90 days (anonymous); 24 months after last contact (with inquiry or account)', 'ANONYMIZE', 1, 'chat', NULL, UTC_TIMESTAMP(3)),
  (5913, 'chat', 'chat_message', 'text_cipher,masked_text,translations_cipher,original_cipher', 'COMMUNICATION', 1, '90 days (anonymous); 24 months after last contact (with inquiry or account)', 'ANONYMIZE', 1, 'chat', NULL, UTC_TIMESTAMP(3)),
  (5914, 'chat', 'chat_summary', 'content_cipher', 'COMMUNICATION', 1, 'same as the conversation', 'ANONYMIZE', 1, 'chat', NULL, UTC_TIMESTAMP(3)),
  (5915, 'chat', 'chat_contact_lock', 'contact_id', 'SECURITY', 0, 'until the contact is anonymized', 'DELETE', 0, 'chat', NULL, UTC_TIMESTAMP(3));
