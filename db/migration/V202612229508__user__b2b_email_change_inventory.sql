-- 归属：user（data_inventory）。B2B 更正邮箱的短留存记录（b2b-#39），id 5908。只插入不存在的行。
INSERT IGNORE INTO data_inventory (id, module, table_name, field_name, category, is_sensitive, retention, deletion_method, legal_hold_applicable, handler, retained_reason, created_at) VALUES
  (5908, 'b2b', 'b2b_contact_email_change', 'contact_id,old_email_cipher,old_email_hash,new_email_hash', 'CONTACT', 1, '30 days; earlier if the contact is anonymized', 'DELETE', 0, 'b2b', NULL, UTC_TIMESTAMP(3));
