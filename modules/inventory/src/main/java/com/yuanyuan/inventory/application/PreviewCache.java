package com.yuanyuan.inventory.application;

import com.yuanyuan.inventory.api.StockApi.PreviewSourcingQuery;
import com.yuanyuan.inventory.api.StockApi.PreviewSourcingResult;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * 选仓预演结果缓存 5 分钟（库存与仓储“交互校验补充：选仓预演”：按 offer + 邮编前 3 位缓存，详情页高并发不压库存库）。
 * 键为“商家 + 邮编前 3 位 + 全部行（offer、数量、主商品 offer，按请求顺序）”，同一组商品在同一邮编区命中；进程内缓存，多实例各自一份，
 * 预演本就允许与提交时的实际选仓不同（以 sourceAndLock 为准）。
 *
 * <p>行不排序：{@code PreviewSourcingResult.allocations} 与请求行按位置一一对应（交易按位置把预演仓对应回计价行），
 * 换了顺序的同一组行若命中同一条缓存，会把仓对应到错误的行（交易缺陷修复 iteration-4 #280）。
 */
@Component
class PreviewCache {

    static final Duration TTL = Duration.ofMinutes(5);
    static final int MAX_ENTRIES = 20_000;

    private record Entry(PreviewSourcingResult result, Instant expiresAt) {}

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private final Clock clock;

    PreviewCache(Clock clock) {
        this.clock = clock;
    }

    static String key(PreviewSourcingQuery q) {
        String zip = q.shipToZip() == null ? "" : q.shipToZip().trim();
        String zip3 = zip.length() >= 3 ? zip.substring(0, 3) : zip;
        String lines = q.lines().stream()
                .map(l -> l.offerId() + "x"
                        + l.quantity().value().stripTrailingZeros().toPlainString() + "p"
                        + (l.parentOfferId() == null ? "" : l.parentOfferId()))
                .collect(Collectors.joining(","));
        return q.sellerId() + "|" + zip3 + "|" + lines;
    }

    PreviewSourcingResult get(String key) {
        Entry e = entries.get(key);
        if (e == null) {
            return null;
        }
        if (!clock.instant().isBefore(e.expiresAt())) {
            entries.remove(key, e);
            return null;
        }
        return e.result();
    }

    void put(String key, PreviewSourcingResult result) {
        Instant now = clock.instant();
        if (entries.size() >= MAX_ENTRIES) {
            entries.values().removeIf(e -> !now.isBefore(e.expiresAt()));
            if (entries.size() >= MAX_ENTRIES) {
                entries.clear();
            }
        }
        entries.put(key, new Entry(result, now.plus(TTL)));
    }

    /** 测试与运维用：清空。 */
    void clear() {
        entries.clear();
    }

    int size() {
        return entries.size();
    }
}
