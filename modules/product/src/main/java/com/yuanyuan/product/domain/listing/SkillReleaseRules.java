package com.yuanyuan.product.domain.listing;

import com.yuanyuan.common.BizException;
import com.yuanyuan.product.api.ListingError;
import java.util.Collection;
import java.util.Comparator;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 技能包发布规则（设计“公网访问与发布”；切片 U4，变更 iteration-5 #270–#272）：版本解析与比较、别名解析（v1 指向最新的 1.x，latest 指向最高主版本）、
 * 双人复核（口径同 payment 的 DualControl：发布人为空或就是复核人时拒绝）、CHANGELOG 段落提取。
 */
public final class SkillReleaseRules {

    public static final String STAGED = "STAGED";
    public static final String PUBLISHED = "PUBLISHED";
    public static final String REJECTED = "REJECTED";
    public static final String DEPRECATED = "DEPRECATED";

    private static final Pattern FIXED = Pattern.compile("(\\d{1,5})\\.(\\d{1,5})\\.(\\d{1,5})");
    private static final Pattern MAJOR_ALIAS = Pattern.compile("v(\\d{1,5})");
    private static final Comparator<int[]> ORDER = Comparator.<int[]>comparingInt(v -> v[0])
            .thenComparingInt(v -> v[1])
            .thenComparingInt(v -> v[2]);

    private SkillReleaseRules() {}

    /** 是否固定版本号（不可变目录），而不是别名。 */
    public static boolean isFixedVersion(String version) {
        return version != null && FIXED.matcher(version).matches();
    }

    public static int major(String version) {
        return parse(version)[0];
    }

    /** 版本比较按数字（1.10.0 高于 1.9.0）。 */
    public static int compare(String a, String b) {
        return ORDER.compare(parse(a), parse(b));
    }

    private static int[] parse(String version) {
        Matcher m = version == null ? null : FIXED.matcher(version);
        if (m == null || !m.matches()) {
            throw new IllegalArgumentException("Not a semantic version: " + version);
        }
        return new int[] {Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))};
    }

    /**
     * 双人复核，与 payment DualControl.requireReviewer 同口径。
     *
     * @throws BizException LISTING_SKILL_REVIEW_REQUIRED：没有发布人，或复核人就是发布人
     */
    public static void requireReviewer(Long publishedBy, long reviewerId) {
        if (publishedBy == null || publishedBy == reviewerId) {
            throw new BizException(ListingError.LISTING_SKILL_REVIEW_REQUIRED);
        }
    }

    /**
     * 按路径里的版本段选择要下发的发布记录。
     *
     * <ul>
     *   <li>固定版本：已发布或已废弃都可下载（不可变目录，废弃只是不再推荐）
     *   <li>vN：该主版本最新的已发布版本；该主版本全部废弃时仍给最新的已废弃版本（旧主版本保留期内不能断）
     *   <li>latest：最高的已发布版本
     * </ul>
     *
     * 未发布（STAGED / REJECTED）的记录不可见。
     */
    public static <T> Optional<T> resolve(
            String alias, Collection<T> rows, Function<T, String> version, Function<T, String> status) {
        if (alias == null) {
            return Optional.empty();
        }
        if (isFixedVersion(alias)) {
            return rows.stream()
                    .filter(r -> alias.equals(version.apply(r)) && served(status.apply(r)))
                    .findFirst();
        }
        Comparator<T> byVersion = (a, b) -> compare(version.apply(a), version.apply(b));
        if ("latest".equals(alias)) {
            return rows.stream().filter(r -> PUBLISHED.equals(status.apply(r))).max(byVersion);
        }
        Matcher m = MAJOR_ALIAS.matcher(alias);
        if (!m.matches()) {
            return Optional.empty();
        }
        int major = Integer.parseInt(m.group(1));
        Optional<T> published = rows.stream()
                .filter(r -> major(version.apply(r)) == major && PUBLISHED.equals(status.apply(r)))
                .max(byVersion);
        return published.isPresent()
                ? published
                : rows.stream()
                        .filter(r -> major(version.apply(r)) == major && DEPRECATED.equals(status.apply(r)))
                        .max(byVersion);
    }

    private static boolean served(String status) {
        return PUBLISHED.equals(status) || DEPRECATED.equals(status);
    }

    /** CHANGELOG 中某版本的段落（“## 1.5.0 — 日期”到下一个二级标题之前，不含标题）；没有时返回空串。 */
    public static String changelogSection(String changelog, String version) {
        if (changelog == null) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        boolean inside = false;
        for (String line : changelog.split("\n", -1)) {
            if (line.startsWith("## ")) {
                if (inside) {
                    break;
                }
                String rest = line.substring(3).trim();
                inside = rest.equals(version) || rest.startsWith(version + " ");
                continue;
            }
            if (inside) {
                out.append(line).append('\n');
            }
        }
        return out.toString().trim();
    }
}
