package com.yuanyuan.selection.domain;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 硬过滤（纯函数；选品页「综合分模型 → 硬性过滤」，平台 SPI 计划 X2 步骤 5；设计变更 platform-spi #621）。任一命中即淘汰、不打分、不进推荐，
 * 命中原因按固定顺序全部记下（原因码稳定，后台与 X3 详情页据此展示）。feed 只缺品牌不淘汰，记提示「按无标识申报」（评审页 A11）。
 */
public final class HardFilters {

    /** 类目在禁售（一期：年龄限制、食品、有效期类，或 selection.blocked-category-ids）或需额外认证的范围。 */
    public static final String CATEGORY_RESTRICTED = "CATEGORY_RESTRICTED";
    /** 标题含第三方品牌或知名 IP（品牌词库命中，或 AI 初筛判「可能」及以上）。 */
    public static final String BRAND_IP = "BRAND_IP";
    /** 建议价下毛利率低于底线。 */
    public static final String MARGIN_BELOW_FLOOR = "MARGIN_BELOW_FLOOR";
    /** 美国仓已验证库存低于阈值（含查不到库存）。 */
    public static final String STOCK_INSUFFICIENT = "STOCK_INSUFFICIENT";
    /** 运费试算没有满足平台承诺时效的方式（含试算不可用）。 */
    public static final String DELIVERY_TOO_SLOW = "DELIVERY_TOO_SLOW";
    /** 重量或尺寸超出平台包邮模型上限。 */
    public static final String PARCEL_OVERSIZE = "PARCEL_OVERSIZE";
    /** feed 必填项（标题、主图、价格）缺失。 */
    public static final String FEED_INCOMPLETE = "FEED_INCOMPLETE";

    /** 提示（不淘汰）：没有品牌，上架时按无标识申报。 */
    public static final String NOTE_NO_BRAND_DECLARE = "NO_BRAND_DECLARE";
    /** 提示（不淘汰）：重量或尺寸未知，没法核对包邮上限。 */
    public static final String NOTE_PARCEL_UNKNOWN = "PARCEL_UNKNOWN";
    /** 提示（不淘汰）：AI 品牌初筛没做成（只按词库），上架前须人工核对。 */
    public static final String NOTE_BRAND_UNCHECKED = "BRAND_SCREEN_UNCHECKED";

    /** 需额外认证的类目合规标记（类目 compliance_flags）。 */
    public static final Set<String> CERTIFICATION_FLAGS = Set.of("CHILDREN");

    private static final Pattern DIMS = Pattern.compile(
            "^\\s*(\\d+(?:\\.\\d+)?)\\s*[xX*×]\\s*(\\d+(?:\\.\\d+)?)\\s*[xX*×]\\s*(\\d+(?:\\.\\d+)?)\\s*$");

    private HardFilters() {}

    /** AI 品牌初筛的结论：LIKELY / POSSIBLE 都淘汰（宁严勿松）；UNCHECKED = 没做成。 */
    public enum BrandRisk {
        NONE,
        POSSIBLE,
        LIKELY,
        UNCHECKED
    }

    /**
     * 过滤阈值（sys_config）。
     *
     * @param blockedCategoryIds selection.blocked-category-ids
     * @param minStock selection.stock.min（50）
     * @param maxDeliveryDays selection.delivery.max-days（8）
     * @param maxWeightGrams selection.parcel.max-weight-g
     * @param maxDimsMm selection.parcel.max-dims-mm（长x宽x高，毫米；比较时各自从大到小排序）
     */
    public record Limits(
            Set<Long> blockedCategoryIds, long minStock, int maxDeliveryDays, int maxWeightGrams, String maxDimsMm) {}

    /**
     * 一个候选的事实（都由代码取到，AI 只给品牌初筛结论）。
     *
     * @param categoryPath 主题映射到的平台类目及其全部祖先（未映射为空集；禁选类目「含子类目」）
     * @param restrictedType 类目的受限类型（AGE / FOOD / PERISHABLE，可空）
     * @param categoryFlags 类目合规标记（PROP65 / HAZMAT / CHILDREN / BATTERIES）
     * @param brandWordHits 标题命中的品牌词（品牌表、合规规则集的品牌 / IP 词）
     * @param stock 美国仓已验证库存（查不到为空）
     * @param fastestMaxDays 可达物流方式里最慢天数的最小值（没有可达方式或试算不可用为空）
     * @param weightGrams 重量（克，未知为 0）
     * @param dimsMm 尺寸（未知为空串）
     */
    public record Facts(
            Set<Long> categoryPath,
            String restrictedType,
            Set<String> categoryFlags,
            List<String> brandWordHits,
            BrandRisk aiBrandRisk,
            boolean meetsMarginFloor,
            BigDecimal marginRate,
            Optional<Long> stock,
            Optional<Integer> fastestMaxDays,
            int weightGrams,
            String dimsMm,
            String title,
            String mainImage,
            boolean hasPrice,
            boolean hasBrand) {}

    public record Hit(String code, String detail) {}

    public record Outcome(List<Hit> hits, List<String> notes) {
        public boolean passed() {
            return hits.isEmpty();
        }

        public List<String> codes() {
            return hits.stream().map(Hit::code).toList();
        }
    }

    public static Outcome check(Facts f, Limits l) {
        List<Hit> hits = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        // 1. 类目
        Optional<Long> blocked = f.categoryPath().stream()
                .filter(l.blockedCategoryIds()::contains)
                .sorted()
                .findFirst();
        if (blocked.isPresent()) {
            hits.add(new Hit(CATEGORY_RESTRICTED, "blocked category " + blocked.get()));
        } else if (f.restrictedType() != null && !f.restrictedType().isBlank()) {
            hits.add(new Hit(CATEGORY_RESTRICTED, "restricted " + f.restrictedType()));
        } else if (f.categoryFlags().stream().anyMatch(CERTIFICATION_FLAGS::contains)) {
            hits.add(new Hit(CATEGORY_RESTRICTED, "certification required"));
        }
        // 2. 品牌 / IP
        if (!f.brandWordHits().isEmpty()) {
            hits.add(new Hit(BRAND_IP, "brand words " + String.join(",", f.brandWordHits())));
        } else if (f.aiBrandRisk() == BrandRisk.LIKELY || f.aiBrandRisk() == BrandRisk.POSSIBLE) {
            hits.add(new Hit(BRAND_IP, "ai screen " + f.aiBrandRisk()));
        }
        if (f.aiBrandRisk() == BrandRisk.UNCHECKED) {
            notes.add(NOTE_BRAND_UNCHECKED);
        }
        // 3. 毛利
        if (!f.meetsMarginFloor()) {
            hits.add(new Hit(MARGIN_BELOW_FLOOR, "margin rate " + f.marginRate().toPlainString()));
        }
        // 4. 库存与时效
        if (f.stock().isEmpty() || f.stock().get() < l.minStock()) {
            hits.add(new Hit(
                    STOCK_INSUFFICIENT,
                    "stock " + f.stock().map(String::valueOf).orElse("unknown")));
        }
        if (f.fastestMaxDays().isEmpty() || f.fastestMaxDays().get() > l.maxDeliveryDays()) {
            hits.add(new Hit(
                    DELIVERY_TOO_SLOW,
                    "fastest " + f.fastestMaxDays().map(String::valueOf).orElse("none")));
        }
        // 5. 重量与尺寸
        Optional<double[]> dims = parseDims(f.dimsMm());
        Optional<double[]> maxDims = parseDims(l.maxDimsMm());
        boolean overWeight = f.weightGrams() > 0 && f.weightGrams() > l.maxWeightGrams();
        boolean overDims = dims.isPresent() && maxDims.isPresent() && exceeds(dims.get(), maxDims.get());
        if (overWeight || overDims) {
            hits.add(new Hit(PARCEL_OVERSIZE, overWeight ? "weight " + f.weightGrams() + "g" : "dims " + f.dimsMm()));
        } else if (f.weightGrams() <= 0 || dims.isEmpty()) {
            notes.add(NOTE_PARCEL_UNKNOWN);
        }
        // 6. feed 必填项（评审页 A11）
        if (blank(f.title()) || blank(f.mainImage()) || !f.hasPrice()) {
            hits.add(new Hit(FEED_INCOMPLETE, blank(f.title()) ? "title" : blank(f.mainImage()) ? "image" : "price"));
        }
        if (!f.hasBrand()) {
            notes.add(NOTE_NO_BRAND_DECLARE);
        }
        return new Outcome(List.copyOf(hits), List.copyOf(notes));
    }

    /** 标题里整词命中的品牌词（不分大小写；词库里少于 3 个字符的词忽略，避免误伤）。按词库顺序、去重。 */
    public static List<String> brandWordHits(String title, List<String> words) {
        if (blank(title)) {
            return List.of();
        }
        String t = " " + title.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ") + " ";
        List<String> out = new ArrayList<>();
        for (String w : words) {
            if (w == null) {
                continue;
            }
            String n = w.toLowerCase(Locale.ROOT)
                    .replaceAll("[^\\p{L}\\p{N}]+", " ")
                    .strip();
            if (n.length() >= 3 && t.contains(" " + n + " ") && !out.contains(w.strip())) {
                out.add(w.strip());
            }
        }
        return out;
    }

    static Optional<double[]> parseDims(String s) {
        if (s == null) {
            return Optional.empty();
        }
        var m = DIMS.matcher(s);
        if (!m.matches()) {
            return Optional.empty();
        }
        double[] d = {Double.parseDouble(m.group(1)), Double.parseDouble(m.group(2)), Double.parseDouble(m.group(3))};
        Arrays.sort(d);
        return Optional.of(d);
    }

    private static boolean exceeds(double[] dims, double[] max) {
        for (int i = 0; i < 3; i++) {
            if (dims[i] > max[i]) {
                return true;
            }
        }
        return false;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
