package com.yuanyuan.common.site;

import java.util.Objects;

/**
 * 本部署的站点品牌（用户 2026-12-17 决定：品牌按业务身份配置）：品牌名与字标写在站点身份上
 * {@code shop.biz.identities."[<站点身份>]".settings.brand.name / wordmark}，沿身份链取（如 {@code vsmall.2c} → {@code 2c}），
 * 由 shop-common 的环境后处理器在启动时写入，与 {@link SiteIdentity}、{@link SiteContext} 一样是进程级只写一次的值。
 * 未初始化（不经 Spring 的单元测试）取美国站的值。
 *
 * <p>用在买家可见、按站点不同的品牌文字：自营卖家与店铺的展示名、邮件模板变量 {@code {{brand}}}、买家站站点设置的
 * {@code brandName} / {@code brandWordmark}。法律主体名不在这里（见站点设置 {@code site.legal.*}）。
 */
public final class SiteBrand {

    /** 美国站品牌名；不经 Spring 启动的单元测试用它。 */
    public static final String DEFAULT_NAME = "VS Goods";

    /** 美国站字标（To C 域名）；不经 Spring 启动的单元测试用它。 */
    public static final String DEFAULT_WORDMARK = "vsgoods.com";

    private static volatile String name;
    private static volatile String wordmark;

    private SiteBrand() {}

    /**
     * 写入品牌名与字标；字标为空时用品牌名。同一进程重复写同一组值无影响，写另一组值抛 {@link IllegalStateException}。
     *
     * @throws IllegalArgumentException 品牌名为空或超过 64 个字符
     */
    public static synchronized void initialize(String brandName, String brandWordmark) {
        Objects.requireNonNull(brandName, "site brand name");
        String n = brandName.strip();
        if (n.isEmpty() || n.length() > 64) {
            throw new IllegalArgumentException("site brand name must be 1-64 characters: " + brandName);
        }
        String w = brandWordmark == null || brandWordmark.isBlank() ? n : brandWordmark.strip();
        if (name != null && (!name.equals(n) || !wordmark.equals(w))) {
            throw new IllegalStateException("site brand already initialized as " + name + " / " + wordmark
                    + " in this process, refusing " + n + " / " + w);
        }
        name = n;
        wordmark = w;
    }

    /** 品牌名（如 VS Goods）。 */
    public static String name() {
        String n = name;
        return n == null ? DEFAULT_NAME : n;
    }

    /** 页头与页脚字标（如 vsgoods.com）。 */
    public static String wordmark() {
        String w = wordmark;
        return w == null ? DEFAULT_WORDMARK : w;
    }

    /** 是否已由配置写入。 */
    public static boolean initialized() {
        return name != null;
    }

    /** 只给测试用：清掉进程内的值。 */
    static synchronized void resetForTest() {
        name = null;
        wordmark = null;
    }
}
