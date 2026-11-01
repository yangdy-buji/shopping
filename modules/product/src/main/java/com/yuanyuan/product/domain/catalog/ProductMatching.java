package com.yuanyuan.product.domain.catalog;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 先匹配后建品的打分（商品领域页“关键流程”）：GTIN 精确命中为 1；品牌 + 型号一致为 0.9，关键属性每多命中一项加分；
 * 否则按标题与关键词的词重合度模糊打分。
 */
public final class ProductMatching {

    public static final String BY_GTIN = "GTIN";
    public static final String BY_MODEL = "MODEL";
    public static final String BY_FUZZY = "FUZZY";

    private ProductMatching() {}

    /** 型号规范化：大写、去掉空格与连字符等分隔符。 */
    public static String normalizeModel(String model) {
        return model == null ? "" : model.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
    }

    /**
     * 型号命中后的得分：0.9 起，关键属性全部命中时到 0.99。
     *
     * @param wanted 查询给出的关键属性 attrId → 规范化取值
     * @param actual 候选产品的属性 attrId → 规范化取值
     */
    public static BigDecimal modelScore(Map<Long, String> wanted, Map<Long, String> actual) {
        if (wanted.isEmpty()) {
            return new BigDecimal("0.90");
        }
        long hits = wanted.entrySet().stream()
                .filter(e -> e.getValue().equals(actual.get(e.getKey())))
                .count();
        BigDecimal ratio = BigDecimal.valueOf(hits).divide(BigDecimal.valueOf(wanted.size()), 4, RoundingMode.HALF_UP);
        return new BigDecimal("0.90")
                .add(ratio.multiply(new BigDecimal("0.09")))
                .setScale(2, RoundingMode.HALF_UP);
    }

    /** 词重合度（Jaccard）映射到 0–0.8。 */
    public static BigDecimal fuzzyScore(String query, String title) {
        Set<String> q = tokens(query);
        Set<String> t = tokens(title);
        if (q.isEmpty() || t.isEmpty()) {
            return BigDecimal.ZERO.setScale(2);
        }
        Set<String> inter = new HashSet<>(q);
        inter.retainAll(t);
        Set<String> union = new HashSet<>(q);
        union.addAll(t);
        return BigDecimal.valueOf(inter.size())
                .multiply(new BigDecimal("0.8"))
                .divide(BigDecimal.valueOf(union.size()), 2, RoundingMode.HALF_UP);
    }

    static Set<String> tokens(String s) {
        if (s == null) {
            return Set.of();
        }
        return Arrays.stream(s.toLowerCase(Locale.ROOT).split("[^a-z0-9]+"))
                .filter(w -> w.length() > 1)
                .collect(Collectors.toSet());
    }
}
