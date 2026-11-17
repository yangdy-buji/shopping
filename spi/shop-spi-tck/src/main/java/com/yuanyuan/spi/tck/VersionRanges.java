package com.yuanyuan.spi.tck;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 契约版本范围（清单 {@code plugin.spiRequires} 的一项：{@code shop-spi-<能力>:<范围>}）。范围用 Maven 写法：{@code [1.0,2.0)}、
 * {@code [1.0,)}、{@code [1.0]}，裸版本 {@code 1.0} 表示至少 1.0。
 *
 * <p>与运行时 {@code com.yuanyuan.spi.runtime.plugin.ContractVersions} 同口径（TCK 不依赖运行时，变更 platform-spi #233）；改一处须同步另一处。
 */
public final class VersionRanges {

    private static final Pattern VERSION = Pattern.compile("^\\d+(\\.\\d+)*$");
    private static final Pattern ARTIFACT = Pattern.compile("^shop-spi-[a-z0-9]([a-z0-9-]*[a-z0-9])?$");

    private VersionRanges() {}

    /** 一项清单条目。 */
    public record Requirement(String artifact, String range) {

        /** 契约的能力名（{@code shop-spi-} 之后的部分）。 */
        public String capability() {
            return artifact.substring("shop-spi-".length());
        }

        @Override
        public String toString() {
            return artifact + ":" + range;
        }
    }

    /** 解析一项；格式不对时为空。 */
    public static Optional<Requirement> parse(String entry) {
        if (entry == null) {
            return Optional.empty();
        }
        int colon = entry.indexOf(':');
        if (colon <= 0) {
            return Optional.empty();
        }
        String artifact = entry.substring(0, colon).trim();
        String range = entry.substring(colon + 1).trim();
        if (!ARTIFACT.matcher(artifact).matches() || !isValidRange(range)) {
            return Optional.empty();
        }
        return Optional.of(new Requirement(artifact, range));
    }

    /** 范围写法是否合法（上下界都是数字版本、下界不大于上界）。 */
    public static boolean isValidRange(String range) {
        if (range == null || range.isBlank()) {
            return false;
        }
        if (!range.startsWith("[") && !range.startsWith("(")) {
            return VERSION.matcher(range).matches();
        }
        if (range.length() < 3 || !(range.endsWith("]") || range.endsWith(")"))) {
            return false;
        }
        String body = range.substring(1, range.length() - 1);
        int comma = body.indexOf(',');
        if (comma < 0) {
            return range.startsWith("[")
                    && range.endsWith("]")
                    && VERSION.matcher(body.trim()).matches();
        }
        String lower = body.substring(0, comma).trim();
        String upper = body.substring(comma + 1).trim();
        if (lower.isEmpty() && upper.isEmpty()) {
            return false;
        }
        if ((!lower.isEmpty() && !VERSION.matcher(lower).matches())
                || (!upper.isEmpty() && !VERSION.matcher(upper).matches())) {
            return false;
        }
        return lower.isEmpty() || upper.isEmpty() || compare(lower, upper) <= 0;
    }

    /** {@code version} 是否在 {@code range} 内（范围须合法）。 */
    public static boolean inRange(String version, String range) {
        if (!range.startsWith("[") && !range.startsWith("(")) {
            return compare(version, range) >= 0;
        }
        boolean lowerInclusive = range.startsWith("[");
        boolean upperInclusive = range.endsWith("]");
        String body = range.substring(1, range.length() - 1);
        int comma = body.indexOf(',');
        if (comma < 0) {
            return compare(version, body.trim()) == 0;
        }
        String lower = body.substring(0, comma).trim();
        String upper = body.substring(comma + 1).trim();
        if (!lower.isEmpty()) {
            int c = compare(version, lower);
            if (c < 0 || (c == 0 && !lowerInclusive)) {
                return false;
            }
        }
        if (!upper.isEmpty()) {
            int c = compare(version, upper);
            return c < 0 || (c == 0 && upperInclusive);
        }
        return true;
    }

    /** 按数字逐段比较，缺的段视为 0。 */
    public static int compare(String a, String b) {
        String[] x = a.split("\\.");
        String[] y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int xi = i < x.length ? Integer.parseInt(x[i].trim()) : 0;
            int yi = i < y.length ? Integer.parseInt(y[i].trim()) : 0;
            if (xi != yi) {
                return Integer.compare(xi, yi);
            }
        }
        return 0;
    }
}
