-- 归属：user（切片 U4，变更 iteration-5 #273、#276）。
-- 1. API Key 未使用提醒标记与设计索引 idx_status_expires（超时与定时任务“开放平台 API Key 到期”）。
-- 2. 技能包发布权限授予预置“自营运营”（id 2）；管理员 * 自动持有。发布人与复核人须是不同员工。
ALTER TABLE open_api_key
  ADD COLUMN unused_reminded_at DATETIME(3) NULL COMMENT '最近一次未使用提醒时间；之后再被使用则重新计算',
  ADD KEY idx_status_expires (status, expires_at);

UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'listing:skill:release'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"listing:skill:release"') AND NOT JSON_CONTAINS(permissions, '"*"');
