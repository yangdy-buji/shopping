-- 归属：user（data_inventory、admin_role）。评价子域的个人数据登记与预置角色权限（迭代 5 切片 5B，变更 iteration-5 #46、#48）。
-- 删除请求由商品模块评价处理器执行（handler = product）：评价与追评匿名化（正文清空、状态 DELETED）、图片删除、历史版本与投票删除。
-- id 段 270–279 归切片 5B（与并行切片错开）；INSERT IGNORE 只插入不存在的行。
INSERT IGNORE INTO data_inventory (id, module, table_name, field_name, category, is_sensitive, retention, deletion_method, legal_hold_applicable, handler, retained_reason, created_at) VALUES
  (270, 'product', 'review', 'user_id,author_name,content', 'COMMUNICATION', 0, 'until deleted by the buyer or account closure', 'ANONYMIZE', 1, 'product', NULL, UTC_TIMESTAMP(3)),
  (271, 'product', 'review_revision', 'content', 'COMMUNICATION', 0, 'until the review is deleted', 'DELETE', 1, 'product', NULL, UTC_TIMESTAMP(3)),
  (272, 'product', 'review_media', 'object_key,url', 'COMMUNICATION', 0, 'until the review is deleted', 'DELETE', 1, 'product', NULL, UTC_TIMESTAMP(3)),
  (273, 'product', 'review_eligibility', 'user_id,order_no', 'COMMERCIAL', 0, '30 days after the review period ends', 'DELETE', 1, 'product', NULL, UTC_TIMESTAMP(3)),
  (274, 'product', 'review_report', 'reporter_id', 'COMMUNICATION', 0, '2 years after handled', 'DELETE', 1, 'product', NULL, UTC_TIMESTAMP(3)),
  (275, 'product', 'review_helpful_vote', 'user_id', 'COMMERCIAL', 0, 'until account closure', 'DELETE', 1, 'product', NULL, UTC_TIMESTAMP(3)),
  (276, 'product', 'review_invite_optout', 'user_id', 'CONSENT', 0, 'until account closure', 'DELETE', 1, 'product', NULL, UTC_TIMESTAMP(3));

-- 预置角色：自营运营（2）获评价审核与商家回复，合规（6）获评价审核（权限点由代码 Permissions 同步到 permission 表）。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'review:moderate'), updated_at = UTC_TIMESTAMP(3)
 WHERE id IN (2, 6) AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"review:moderate"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'review:reply'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"review:reply"') AND NOT JSON_CONTAINS(permissions, '"*"');
