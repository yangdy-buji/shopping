package com.yuanyuan.common.config;

import java.util.regex.Pattern;

/**
 * 买家接受的法律条款版本（设计“隐私与合规（美国）”：下单、注册时记录所接受的条款版本；设计变更 iteration-4 #147、#204）。
 *
 * <p>唯一来源是 sys_config {@value #TERMS_VERSION_KEY}（与法律页面的 “Last updated” 日期一致，如 2026-11-02），运营发布新版
 * Terms of Use 时与页面日期一起修改，无需重启。注册（user.terms_version 与 TERMS 同意记录）与下单（parent_order.terms_version）
 * 都在服务端按提交时的当前版本记录，不信任客户端上报——参照亚马逊等主流电商“下单即视为接受当时有效的条款”的做法。
 */
public final class LegalVersions {

    /** 当前 Terms of Use 版本的配置键。 */
    public static final String TERMS_VERSION_KEY = "site.legal.terms-version";

    /** 配置缺失或不合法时的版本：当前法律页面的 Last updated（buyer-web LEGAL_LAST_UPDATED）。 */
    public static final String DEFAULT_TERMS_VERSION = "2026-11-02";

    /** 版本号写入 VARCHAR(32) 列：只允许字母、数字与 . _ -。 */
    private static final Pattern VERSION = Pattern.compile("^[A-Za-z0-9._-]{1,32}$");

    private LegalVersions() {}

    /** 当前条款版本；配置为空或格式不合法（配置错误）时用 {@link #DEFAULT_TERMS_VERSION}。 */
    public static String termsVersion(SysConfig config) {
        String v = config.getString(TERMS_VERSION_KEY, DEFAULT_TERMS_VERSION).trim();
        return VERSION.matcher(v).matches() ? v : DEFAULT_TERMS_VERSION;
    }
}
