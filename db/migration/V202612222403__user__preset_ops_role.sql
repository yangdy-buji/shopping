-- 归属：user（admin_role）。一期收尾切片 F（变更 iteration-4 #397，检查表 D1）：预置角色“运维”，授予参数与功能开关 system:config
-- （runbook 止血步骤“后台关功能开关”的值班人员；system:config 同时覆盖搜索索引重建与售后超时配置）与审计日志查看 system:audit
-- （核对谁在何时改了什么）。管理员（id 1）为 "*"，已含 system:config，无需授予。已存在同 id 或同名角色（运营在后台建过）时不覆盖。
INSERT INTO admin_role (id, name, permissions, preset, created_at, updated_at)
SELECT 8, '运维', JSON_ARRAY('system:config', 'system:audit'), 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)
  FROM DUAL
 WHERE NOT EXISTS (SELECT 1 FROM admin_role x WHERE x.id = 8 OR x.name = '运维');
