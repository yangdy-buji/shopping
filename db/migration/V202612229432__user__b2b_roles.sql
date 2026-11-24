-- 归属：user（admin_role）。B2B 贸易站步 1（设计 22-B2B 贸易站 §4.1）：新权限点 b2b:listing（商品展示内容与类目）、b2b:publish（站点发布与回滚，敏感）、
-- b2b:kb（知识库）；预置角色 B2B 业务员（id 32：listing）、B2B 主管（id 33：listing、publish、kb）。管理员（id 1）持有 "*"，自动包含新权限点，无需追加。
-- 角色 id 避开已用的 1–8、29–31。
INSERT INTO admin_role (id, name, permissions, preset, created_at, updated_at)
SELECT 32, 'B2B 业务员', JSON_ARRAY('b2b:listing'), 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)
  FROM DUAL
 WHERE NOT EXISTS (SELECT 1 FROM admin_role x WHERE x.id = 32 OR x.name = 'B2B 业务员');
INSERT INTO admin_role (id, name, permissions, preset, created_at, updated_at)
SELECT 33, 'B2B 主管', JSON_ARRAY('b2b:listing', 'b2b:publish', 'b2b:kb'), 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)
  FROM DUAL
 WHERE NOT EXISTS (SELECT 1 FROM admin_role x WHERE x.id = 33 OR x.name = 'B2B 主管');
