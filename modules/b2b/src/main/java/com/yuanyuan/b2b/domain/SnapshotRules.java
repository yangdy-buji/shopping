package com.yuanyuan.b2b.domain;

import com.yuanyuan.b2b.domain.SnapshotModel.Listing;
import com.yuanyuan.b2b.domain.SnapshotModel.Redirect;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * JSON Schema 管不到的规则：站点构建会因此失败的，在上传前查掉（对应站点 validateSnapshot）。
 * 站点旧跳转占用的商品链接名见 {@link ReservedSlugs}；站点其余的静态页与 public/_redirects 平台看不到，快照跳转撞上的仍由站点构建拒绝
 * （表现为等待上线超时）。
 */
public final class SnapshotRules {

    /** 固定页 product-catalog 占用的 slug。 */
    public static final Set<String> RESERVED_LISTING_SLUGS = Set.of("catalog");

    /** Cloudflare Pages 上限 2000 条，站点自带 192 条，快照每条展开成 2 条。 */
    public static final int MAX_REDIRECTS = 900;

    private SnapshotRules() {}

    public static List<String> problems(SnapshotModel s) {
        List<String> out = new ArrayList<>();
        duplicates(out, "category slug", s.categories(), SnapshotModel.Category::slug);
        duplicates(out, "listing slug", s.listings(), Listing::slug);
        duplicates(out, "listing refNo", s.listings(), Listing::refNo);
        duplicates(out, "kb code", s.kb(), SnapshotModel.Kb::code);
        duplicates(out, "redirect source", s.redirects(), Redirect::from);
        Set<String> categories =
                s.categories().stream().map(SnapshotModel.Category::slug).collect(Collectors.toSet());
        for (Listing l : s.listings()) {
            if (!categories.contains(l.category())) {
                out.add("listing " + l.slug() + " refers to unknown category " + l.category());
            }
            if (RESERVED_LISTING_SLUGS.contains(l.slug())) {
                out.add("listing slug " + l.slug() + " is reserved");
            }
            if (ReservedSlugs.redirected(l.slug())) {
                out.add("listing slug " + l.slug() + " is taken by a legacy redirect of the site");
            }
        }
        redirects(out, s);
        return out;
    }

    private static void redirects(List<String> out, SnapshotModel s) {
        if (s.redirects().size() > MAX_REDIRECTS) {
            out.add("more than " + MAX_REDIRECTS + " redirects");
            return;
        }
        Set<String> routes = generatedRoutes(s);
        Set<String> sources = s.redirects().stream().map(Redirect::from).collect(Collectors.toSet());
        for (Redirect r : s.redirects()) {
            if (!validFrom(r.from()) || !validTo(r.to())) {
                out.add("redirect " + printable(r.from()) + " is not valid");
                continue;
            }
            String to = bare(targetPath(r.to()));
            if (r.from().equals(to)) {
                out.add("redirect " + r.from() + " points at itself");
            } else if (routes.contains(r.from())) {
                out.add("redirect source " + r.from() + " would shadow a generated page");
            } else if (!r.to().startsWith("https://") && sources.contains(to)) {
                out.add("redirect " + r.from() + " chains into another redirect");
            }
        }
    }

    private static Set<String> generatedRoutes(SnapshotModel s) {
        Set<String> paths = new HashSet<>(Set.of("/", "/zh", "/zh/", "/product-catalog", "/zh/product-catalog"));
        for (Listing l : s.listings()) {
            paths.add("/product-" + l.slug());
            paths.add("/zh/product-" + l.slug());
        }
        return paths;
    }

    private static boolean validFrom(String from) {
        return from != null
                && from.startsWith("/")
                && ascii(from)
                && !from.contains("//")
                && !from.endsWith(".html")
                && from.chars().noneMatch(c -> "*:#?".indexOf(c) >= 0);
    }

    private static boolean validTo(String to) {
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

    private static String printable(String s) {
        return s == null ? "null" : s.replaceAll("[^\\x21-\\x7E]", "?");
    }

    private static String targetPath(String to) {
        return to.split("[?#]", 2)[0];
    }

    private static String bare(String path) {
        return path.endsWith(".html") ? path.substring(0, path.length() - ".html".length()) : path;
    }

    private static <T> void duplicates(List<String> out, String what, List<T> items, Function<T, String> key) {
        Set<String> seen = new HashSet<>();
        for (T t : items) {
            if (!seen.add(key.apply(t))) {
                out.add("duplicate " + what + " " + printable(key.apply(t)));
            }
        }
    }
}
