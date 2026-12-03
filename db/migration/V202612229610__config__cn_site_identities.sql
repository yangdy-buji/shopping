-- 归属：config。中国站设计 §5.4 第 3 条（变更 cn-#5、cn-#19）：中国站 vsshop.cn 的业务身份用普通迁移种下、缺省停用。
-- 美国站库里同样有这些行，始终停用、不生效（启动校验只看本站点子树）；中国站库由一次性命令角色 site-init 启用它们并停用美国站与 B2B 身份。
-- CNY 支付路由随 C3-1（微信支付、支付宝接入包）一起种下。
INSERT INTO biz_identity (code, name, parent_code, status, created_at, updated_at) VALUES
  ('vsshop.2c',                 '站点 vsshop.cn',     '2c',             'DISABLED', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('self.vsshop.2c',            '自营（中国站）',     'vsshop.2c',      'DISABLED', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('voucher.self.vsshop.2c',    '自营 · 服务券（中国站）',     'self.vsshop.2c', 'DISABLED', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('credential.self.vsshop.2c', '自营 · 电子凭证（中国站）',   'self.vsshop.2c', 'DISABLED', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('dropship.self.vsshop.2c',   '自营 · 供应商直发（中国站）', 'self.vsshop.2c', 'DISABLED', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
