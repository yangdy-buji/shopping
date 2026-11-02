-- 归属：config（迭代 4 切片 4 前端合规与质量；用户决定 #3、#5，设计变更 iteration-4 #80–#83）。
-- 法律与政策页面草稿（Draft — pending legal review）：功能开关 site.legal-pages 默认关闭——关闭时页面 404 + noindex、页脚不链接、
-- 不显示 “Your Privacy Choices” 入口；律师审阅并替换正文后由运营在管理后台开启。
-- GA4 衡量 ID：sys_config web.ga4.measurement-id，空 = 关闭（买家端不加载 gtag）；须在同意分析类 Cookie 后才加载。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at)
VALUES ('site.legal-pages', 0, NULL,
        'Legal and policy pages (drafts pending legal review); off = pages 404, no footer links, no Your Privacy Choices link',
        0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at)
VALUES ('web.ga4.measurement-id', '', 'STRING',
        'GA4 measurement ID (G-XXXXXXX); empty = analytics disabled. Loaded only after analytics consent, never on checkout/pay',
        0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
