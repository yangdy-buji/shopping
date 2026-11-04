-- 归属：user（admin_role）。切片 U3 新权限点（权限点本身由应用启动时同步到 permission；管理员 id 1 为 "*" 无需授予；角色被运营改名或已含该权限时不动）：
-- system:job 定时任务（变更 iteration-5 #240）给“运维”（id 8）；cms:page 帮助中心、notification:template 通知模板（#243、#246）给“自营运营”（id 2）；tax:config 税务配置（#253）给“财务”（id 5）。
UPDATE admin_role
   SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'system:job'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 8 AND name = '运维' AND NOT JSON_CONTAINS(permissions, '"system:job"');
UPDATE admin_role
   SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'cms:page'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND name = '自营运营' AND NOT JSON_CONTAINS(permissions, '"cms:page"');
UPDATE admin_role
   SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'notification:template'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND name = '自营运营' AND NOT JSON_CONTAINS(permissions, '"notification:template"');
UPDATE admin_role
   SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'tax:config'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 5 AND name = '财务' AND NOT JSON_CONTAINS(permissions, '"tax:config"');
