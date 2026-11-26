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

    /** 见 {@link RedirectRules#MAX_REDIRECTS}。 */
    public static final int MAX_REDIRECTS = RedirectRules.MAX_REDIRECTS;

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
            if (!RedirectRules.validFrom(r.from()) || !RedirectRules.validTo(r.to())) {
                out.add("redirect " + printable(r.from()) + " is not valid");
                continue;
            }
            String to = RedirectRules.bare(RedirectRules.targetPath(r.to()));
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
        Set<String> paths = new HashSet<>(RedirectRules.FIXED_PAGES);
        for (Listing l : s.listings()) {
            paths.addAll(RedirectRules.productPaths(l.slug()));
        }
        return paths;
    }

    private static String printable(String s) {
        return s == null ? "null" : s.replaceAll("[^\\x21-\\x7E]", "?");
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
