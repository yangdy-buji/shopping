-- 归属：config（review 跟进 D #204；设计“隐私与合规（美国）”：下单、注册时记录所接受的条款版本）。
-- 当前 Terms of Use 版本：与法律页面 “Last updated”（November 2, 2026）一致；运营发布新版条款时与页面日期一起修改。
-- 注册（user.terms_version、TERMS 同意记录）与下单（parent_order.terms_version）都按提交时的当前值记录（LegalVersions）。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at)
VALUES ('site.legal.terms-version', '2026-11-02', 'STRING',
        'Current Terms of Use version (the Last updated date of the legal pages); recorded on sign-up and on every order',
        0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
