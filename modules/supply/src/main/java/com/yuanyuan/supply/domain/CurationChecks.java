package com.yuanyuan.supply.domain;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 货源候选的自动校验（纯函数；供应链页「核心流程 1. 选品入库」第 3 步、评审页 A11；平台 SPI 计划 S8，platform-spi #393）。
 *
 * <p>六项，每项给出 PASS / WARN / FAIL：
 * <ul>
 *   <li>{@code CATEGORY}：供应商类目在 {@code supply_category_mapping} 标为禁售 → FAIL；没有映射 → WARN（发品时由运营选平台类目）。
 *   <li>{@code BRAND}：属性里带品牌（brand / Brand / 品牌）且不是无品牌（generic、unbranded、none、no brand）→ WARN（第三方品牌需授权，自营默认不上）。
 *   <li>{@code WEIGHT_DIMENSIONS}：每个启用变体都有重量与尺寸 → PASS，否则 FAIL（运费与 feed 都要用）。
 *   <li>{@code STOCK}：每个启用变体的库存 ≥ 阈值 → PASS；有变体低于阈值 → FAIL；没有任何库存数据（人工供应商尚未录入）→ WARN。
 *   <li>{@code LEAD_TIME}：供应商承诺的发货天数 ≤ 上限 → PASS，否则 FAIL。运费试算（时效 ≤ 承诺上限的运输方式）需要供应商的运费端口，
 *       没有该端口时只按发货天数判断（人工供应商）。
 *   <li>{@code FEED}：标题 1–150 字符、每个启用变体都有成本 → PASS，否则 FAIL；没有 GTIN 时仍 PASS（按无标识商品申报，品牌填自有店铺品牌）。
 * </ul>
 * 校验只是提示：通过 / 驳回由运营决定，FAIL 不阻止审核（与「商品巡检」一致，规则结论给人看）。
 */
public final class CurationChecks {

    public static final String PASS = "PASS";
    public static final String WARN = "WARN";
    public static final String FAIL = "FAIL";

    private CurationChecks() {}

    /**
     * @param stock 该变体各仓库存合计；没有任何库存数据为 {@code null}
     */
    public record Variant(String extVariantId, Integer weightG, String dimsMm, BigDecimal cost, Long stock) {}

    /**
     * @param categoryBlocked 类目映射里的禁售标记；没有映射为 {@code null}
     * @param attributes 货源属性（可空）
     */
    public record Input(
            String title,
            Boolean categoryBlocked,
            Map<String, String> attributes,
            List<Variant> variants,
            int slaDays,
            int maxSlaDays,
            long minStock) {}

    /** @param detail 英文短说明（运营看原因，带变体 id；不含个人信息） */
    public record Check(String code, String result, String detail) {}

    public static List<Check> run(Input in) {
        List<Check> out = new ArrayList<>();
        out.add(category(in.categoryBlocked()));
        out.add(brand(in.attributes()));
        out.add(dimensions(in.variants()));
        out.add(stock(in.variants(), in.minStock()));
        out.add(
                in.slaDays() <= in.maxSlaDays()
                        ? new Check("LEAD_TIME", PASS, "ships in " + in.slaDays() + " day(s)")
                        : new Check(
                                "LEAD_TIME", FAIL, "ships in " + in.slaDays() + " day(s), limit " + in.maxSlaDays()));
        out.add(feed(in.title(), in.variants()));
        return out;
    }

    /** 整体结论：有 FAIL 为 FAIL，否则有 WARN 为 WARN，否则 PASS。 */
    public static String overall(List<Check> checks) {
        if (checks.stream().anyMatch(c -> FAIL.equals(c.result()))) {
            return FAIL;
        }
        return checks.stream().anyMatch(c -> WARN.equals(c.result())) ? WARN : PASS;
    }

    private static Check category(Boolean blocked) {
        if (blocked == null) {
            return new Check("CATEGORY", WARN, "category not mapped");
        }
        return blocked ? new Check("CATEGORY", FAIL, "category is blocked") : new Check("CATEGORY", PASS, "");
    }

    private static Check brand(Map<String, String> attributes) {
        if (attributes != null) {
            for (Map.Entry<String, String> e : attributes.entrySet()) {
                String k = e.getKey() == null ? "" : e.getKey().trim().toLowerCase(Locale.ROOT);
                if (k.equals("brand") || k.equals("品牌")) {
                    String v = e.getValue() == null ? "" : e.getValue().trim();
                    String lower = v.toLowerCase(Locale.ROOT);
                    if (!v.isEmpty()
                            && !List.of("generic", "unbranded", "none", "no brand", "n/a")
                                    .contains(lower)) {
                        return new Check("BRAND", WARN, "third-party brand: " + truncate(v, 60));
                    }
                }
            }
        }
        return new Check("BRAND", PASS, "");
    }

    private static Check dimensions(List<Variant> variants) {
        List<String> missing = variants.stream()
                .filter(v -> v.weightG() == null
                        || v.weightG() <= 0
                        || v.dimsMm() == null
                        || v.dimsMm().isBlank())
                .map(Variant::extVariantId)
                .toList();
        if (variants.isEmpty()) {
            return new Check("WEIGHT_DIMENSIONS", FAIL, "no variants");
        }
        return missing.isEmpty()
                ? new Check("WEIGHT_DIMENSIONS", PASS, "")
                : new Check("WEIGHT_DIMENSIONS", FAIL, "missing weight or dimensions: " + join(missing));
    }

    private static Check stock(List<Variant> variants, long minStock) {
        if (variants.isEmpty() || variants.stream().allMatch(v -> v.stock() == null)) {
            return new Check("STOCK", WARN, "no stock reported yet");
        }
        List<String> low = variants.stream()
                .filter(v -> v.stock() == null || v.stock() < minStock)
                .map(Variant::extVariantId)
                .toList();
        return low.isEmpty()
                ? new Check("STOCK", PASS, "")
                : new Check("STOCK", FAIL, "below " + minStock + ": " + join(low));
    }

    private static Check feed(String title, List<Variant> variants) {
        List<String> problems = new ArrayList<>();
        if (title == null || title.isBlank() || title.length() > 150) {
            problems.add("title must be 1-150 characters");
        }
        List<String> noCost = variants.stream()
                .filter(v -> v.cost() == null || v.cost().signum() <= 0)
                .map(Variant::extVariantId)
                .toList();
        if (!noCost.isEmpty()) {
            problems.add("missing cost: " + join(noCost));
        }
        return problems.isEmpty()
                ? new Check("FEED", PASS, "no GTIN: submit as an unidentified product")
                : new Check("FEED", FAIL, String.join("; ", problems));
    }

    private static String join(List<String> ids) {
        String s = String.join(", ", ids.subList(0, Math.min(ids.size(), 5)));
        return ids.size() > 5 ? s + " (+" + (ids.size() - 5) + ")" : s;
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
