package com.yuanyuan.b2b.domain;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 站点重定向（b2b_redirect → 快照 redirects → 站点 _redirects，一律 301）的路径规则，后台手工写入与快照校验（{@link SnapshotRules}）共用。
 *
 * <p>站点按 {@code from} 精确匹配（站点另补 {@code .html} 形式），{@code to} 是站内路径或 https 地址。站点拒绝：自指、链（目标本身是一条跳转的来源）
 * 与环、来源是生成的页面。类目没有单独的页面，类目页 = 目录页的锚点 {@code /product-catalog#{类目 slug}}（与站点旧跳转、面包屑一致）。
 */
public final class RedirectRules {

    /** Cloudflare Pages 上限 2000 条，站点自带 192 条，快照每条展开成 2 条。 */
    public static final int MAX_REDIRECTS = 900;

    /** b2b_redirect 两列的宽度。 */
    public static final int MAX_PATH = 255;

    /** 站点固定生成的页面（商品页另算）。 */
    public static final Set<String> FIXED_PAGES = Set.of("/", "/zh", "/zh/", "/product-catalog", "/zh/product-catalog");

    private static final String EN_PRODUCT = "/product-";
    private static final String ZH_PRODUCT = "/zh/product-";

    /** 后台手工写入被拒的原因（各对应一个 B2bError）。 */
    public enum Problem {
        /** 不是站内路径（须以单个 / 开头、可见 ASCII、来源不带 * : ? # 与 .html 结尾、不超过列宽）。 */
        INVALID,
        /** 指向自己，或与已有跳转成链 / 成环。 */
        LOOP,
        /** 来源是站点上的页面（固定页、已上架商品、站点旧跳转占用的商品页）。 */
        SHADOWS_PAGE
    }

    private RedirectRules() {}

    /** 商品的两个页面路径（英文、中文）。 */
    public static List<String> productPaths(String slug) {
        return List.of(EN_PRODUCT + slug, ZH_PRODUCT + slug);
    }

    /** 商品页路径 → 同语言的类目页（目录页锚点）；类目查不到（null）时为目录页。 */
    public static String categoryPage(String productPath, String categorySlug) {
        String catalog = (productPath.startsWith("/zh/") ? "/zh" : "") + "/product-catalog";
        return categorySlug == null || categorySlug.isBlank() ? catalog : catalog + "#" + categorySlug;
    }

    /** 路径是商品页时取出 slug。 */
    public static Optional<String> listingSlug(String path) {
        String prefix = path.startsWith(ZH_PRODUCT) ? ZH_PRODUCT : path.startsWith(EN_PRODUCT) ? EN_PRODUCT : null;
        if (prefix == null || path.length() == prefix.length()) {
            return Optional.empty();
        }
        String slug = path.substring(prefix.length());
        return slug.equals("catalog") ? Optional.empty() : Optional.of(slug);
    }

    /** 跳转实际落到的路径：去掉查询串、片段与 .html（站点同样这样比）。 */
    public static String target(String to) {
        return bare(to.split("[?#]", 2)[0]);
    }

    /**
     * 后台手工写一条跳转的判定。
     *
     * @param sources 现有跳转的来源（不含这一条）
     * @param targets 现有跳转的落点（{@link #target}，不含这一条）
     * @param publishedListing 来源是已上架商品的页面
     */
    public static Optional<Problem> check(
            String from, String to, Set<String> sources, Set<String> targets, boolean publishedListing) {
        if (from == null
                || to == null
                || from.length() > MAX_PATH
                || to.length() > MAX_PATH
                || !validFrom(from)
                || !to.startsWith("/")
                || !validTo(to)) {
            return Optional.of(Problem.INVALID);
        }
        if (FIXED_PAGES.contains(from)
                || publishedListing
                || listingSlug(from).filter(ReservedSlugs::redirected).isPresent()) {
            return Optional.of(Problem.SHADOWS_PAGE);
        }
        String lands = target(to);
        if (from.equals(lands) || sources.contains(lands) || targets.contains(from)) {
            return Optional.of(Problem.LOOP);
        }
        return Optional.empty();
    }

    static boolean validFrom(String from) {
        return from != null
                && from.startsWith("/")
                && ascii(from)
                && !from.contains("//")
                && !from.endsWith(".html")
                && from.chars().noneMatch(c -> "*:#?".indexOf(c) >= 0);
    }

    static boolean validTo(String to) {
        if (to == null || !ascii(to) || to.contains("*")) {
            return false;
        }
        if (to.startsWith("https://")) {
            String host = to.substring("https://".length());
            return !host.isEmpty() && !host.startsWith("/");
        }
        return to.startsWith("/") && !targetPath(to).contains("//") && !to.contains(":");
    }

    /** 可见 ASCII（不含空白与控制字符）；其他字符要先百分号编码。 */
    private static boolean ascii(String s) {
        return s.chars().allMatch(c -> c > 0x20 && c < 0x7F);
    }

    static String targetPath(String to) {
        return to.split("[?#]", 2)[0];
    }

    static String bare(String path) {
        return path.endsWith(".html") ? path.substring(0, path.length() - ".html".length()) : path;
    }
}
