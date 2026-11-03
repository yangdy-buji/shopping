-- 法律页面邮寄地址（用户 2026-11-03 提供；设计变更 iteration-4 #141、检查表 D7）。
-- 只在仍为空时写入，不覆盖后台已改过的值。实体名与联系邮箱（VoyageSeek LLC、support@voyageseekllc.com）同日经用户确认，值不变。
UPDATE sys_config
SET config_value = '30 N Gould St Ste N, Sheridan, WY 82801',
    description  = 'Postal mailing address of the legal entity, one line (confirmed by owner 2026-11-03)',
    version      = version + 1,
    updated_at   = UTC_TIMESTAMP(3)
WHERE config_key = 'site.legal.address'
  AND (config_value IS NULL OR config_value = '');
