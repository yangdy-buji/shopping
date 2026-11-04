package com.yuanyuan.search.domain;

import com.yuanyuan.search.api.TermAction;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 全部已启用干预规则的内存快照（纯函数）：按归一化后的查询词精确匹配，并判定生效时间窗。
 * 同一词的多条规则合并；REDIRECT 与整词 BLOCK 优先于其余动作，由调用方按 {@link Applied} 的字段先后判断。
 */
public final class TermRuleSet {

    /**
     * @param productIds PIN 的产品（保持配置顺序）、BLOCK 配置的产品
     * @param familyIds BLOCK 按款隐藏（保存时由产品解析），为空表示屏蔽整个词
     * @param url REDIRECT
     * @param field BOOST / BURY 的字段
     * @param value BOOST / BURY 的字段值
     * @param factor BOOST / BURY 的系数
     */
    public record Rule(
            String query,
            TermAction action,
            List<Long> productIds,
            List<Long> familyIds,
            String url,
            String field,
            String value,
            BigDecimal factor,
            Instant startAt,
            Instant endAt) {

        boolean activeAt(Instant now) {
            return (startAt == null || !now.isBefore(startAt)) && (endAt == null || now.isBefore(endAt));
        }
    }

    public record Boost(String field, String value, BigDecimal factor) {}

    /** 一个查询词命中的干预结果。 */
    public record Applied(
            String redirectUrl,
            boolean blocked,
            List<Long> pinnedProductIds,
            List<Long> hiddenFamilyIds,
            List<Boost> boosts) {

        public static final Applied NONE = new Applied(null, false, List.of(), List.of(), List.of());

        public boolean none() {
            return this == NONE;
        }
    }

    public static final TermRuleSet EMPTY = new TermRuleSet(List.of());

    private final Map<String, List<Rule>> byQuery;

    public TermRuleSet(List<Rule> rules) {
        this.byQuery = rules.stream().collect(Collectors.groupingBy(Rule::query));
    }

    public Applied match(String normalizedQuery, Instant now) {
        List<Rule> rules = byQuery.get(normalizedQuery);
        if (rules == null) {
            return Applied.NONE;
        }
        String redirect = null;
        boolean blocked = false;
        Set<Long> pinned = new LinkedHashSet<>();
        Set<Long> hidden = new LinkedHashSet<>();
        List<Boost> boosts = new ArrayList<>();
        boolean any = false;
        for (Rule r : rules) {
            if (!r.activeAt(now)) {
                continue;
            }
            any = true;
            switch (r.action()) {
                case REDIRECT -> redirect = r.url();
                case BLOCK -> {
                    if (r.familyIds().isEmpty()) {
                        blocked = true;
                    } else {
                        hidden.addAll(r.familyIds());
                    }
                }
                case PIN -> pinned.addAll(r.productIds());
                case BOOST, BURY -> boosts.add(new Boost(r.field(), r.value(), r.factor()));
            }
        }
        if (!any) {
            return Applied.NONE;
        }
        return new Applied(redirect, blocked, List.copyOf(pinned), List.copyOf(hidden), List.copyOf(boosts));
    }

    /** 该词是否被整词屏蔽（联想与热搜据此剔除）。 */
    public boolean blocked(String normalizedQuery, Instant now) {
        return match(normalizedQuery, now).blocked();
    }
}
