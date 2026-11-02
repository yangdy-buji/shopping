-- 归属：config（迭代 4 上线前收尾 C：法律页面上线；设计变更 iteration-4 #140–#142）。
-- 用户决定（2026-11-02）：法律页面先上线，正式上线前再由用户 review（取代决定 #3 的“律师审完再开启”）。
-- 1) 功能开关 site.legal-pages 默认打开：页面可访问、页脚链接与 “Your Privacy Choices” 入口显示；运营仍可在管理后台关闭（关闭时 404）。
--    只把仍为关闭的行打开（前向兼容：N−1 镜像只读 enabled，不受影响）。
UPDATE feature_flag
SET enabled     = 1,
    description = 'Legal and policy pages (live; owner review before public launch); off = pages 404, no footer links, no Your Privacy Choices link',
    version     = version + 1,
    updated_at  = UTC_TIMESTAMP(3)
WHERE flag_key = 'site.legal-pages'
  AND enabled = 0;

-- 2) 页面上的法律实体、联系邮箱与邮寄地址改为可热调配置（经 GET /api/buyer/v1/site/settings 下发，buyer-web 缓存 60 秒）。
--    默认值为推断，须用户确认（docs/legal/review-checklist.md）：实体名依据告警邮箱域名 voyageseekllc.com；地址未配置时页面显示“请通过邮箱联系”。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at)
VALUES ('site.legal.entity-name', 'VoyageSeek LLC', 'STRING',
        'Legal entity that operates the store, shown on legal pages (inferred default; owner to confirm)',
        0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
       ('site.legal.contact-email', 'support@voyageseekllc.com', 'STRING',
        'Customer support / privacy / legal notice email shown on legal pages (inferred default; owner to confirm)',
        0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
       ('site.legal.address', '', 'STRING',
        'Postal mailing address of the legal entity, one line; empty = pages ask customers to contact us by email',
        0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
