package com.yuanyuan.inventory.application;

import com.yuanyuan.common.cache.LocalCacheInvalidation;
import com.yuanyuan.inventory.api.StockApi.PreviewSourcingQuery;
import com.yuanyuan.inventory.api.StockApi.PreviewSourcingResult;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 选仓预演结果缓存 5 分钟（库存与仓储“交互校验补充：选仓预演”：按 offer + 邮编前 3 位缓存，详情页高并发不压库存库）。
 * 键为“商家 + 邮编前 3 位 + 全部行（offer、数量、主商品 offer，按请求顺序）”，同一组商品在同一邮编区命中；进程内缓存，多实例各自一份，
 * 预演本就允许与提交时的实际选仓不同（以 sourceAndLock 为准）。
 *
 * <p>失效（提示文案 I18N 第二阶段 · 交易顺带修复，iteration-4 #295）：交易提交时实际预占仓与预演分组不一致（换仓回滚、
 * TRADE_PRICE_CHANGED）说明库存已变化，交易经 {@code StockApi.evictPreview} 按 (卖家, offer) 清掉含这些 offer 的条目，
 * 买家立即重新确认时预演按当前库存重算。本实例先清，再经 {@link LocalCacheInvalidation}（Redis pub/sub）广播给其他实例（iteration-4 #333）；
 * 广播丢失时其他实例的条目最多陈旧 5 分钟。
 *
 * <p>有行分不到仓（缺货）的结果只缓存 10 秒：补库存、取消订单、供应商同步都会让它变成可配送，长缓存会让买家补货后仍看到
 * “无法配送”（iteration-5 #1078）。
 *
 * <p>行不排序：{@code PreviewSourcingResult.allocations} 与请求行按位置一一对应（交易按位置把预演仓对应回计价行），
 * 换了顺序的同一组行若命中同一条缓存，会把仓对应到错误的行（交易缺陷修复 iteration-4 #280）。
 */
@Component
class PreviewCache {

    static final Duration TTL = Duration.ofMinutes(5);
    static final Duration UNDELIVERABLE_TTL = Duration.ofSeconds(10);
    static final int MAX_ENTRIES = 20_000;

    /** @param offers 请求中出现的 offer（行与赠品的主商品），失效时按它匹配 */
    private record Entry(PreviewSourcingResult result, Instant expiresAt, long sellerId, Set<Long> offers) {}

    /** 跨实例失效的主题（频道 shop:cache-evict:inventory.preview），负载 "卖家:offer,offer,…"。 */
    static final String TOPIC = "inventory.preview";

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private final Clock clock;
    private final LocalCacheInvalidation invalidation;

    PreviewCache(Clock clock) {
        this(clock, null);
    }

    @Autowired
    PreviewCache(Clock clock, LocalCacheInvalidation invalidation) {
        this.clock = clock;
        this.invalidation = invalidation;
        if (invalidation != null) {
            invalidation.subscribe(TOPIC, this::onEvictMessage);
        }
    }

    /** 广播失效给其他实例（本实例已先清）；发布失败只记日志，其他实例按 TTL 过期。 */
    void broadcastEvict(long sellerId, Collection<Long> offerIds) {
        if (invalidation == null || offerIds == null || offerIds.isEmpty()) {
            return;
        }
        invalidation.broadcast(TOPIC, encode(sellerId, offerIds));
    }

    static String encode(long sellerId, Collection<Long> offerIds) {
        return sellerId + ":" + offerIds.stream().map(String::valueOf).collect(Collectors.joining(","));
    }

    /** 收到失效消息（含本实例自己发出的，重复清除无副作用）；格式不对的消息忽略。 */
    void onEvictMessage(String payload) {
        if (payload == null) {
            return;
        }
        int i = payload.indexOf(':');
        if (i <= 0) {
            return;
        }
        try {
            long seller = Long.parseLong(payload.substring(0, i));
            Set<Long> offers = new HashSet<>();
            for (String part : payload.substring(i + 1).split(",")) {
                if (!part.isBlank()) {
                    offers.add(Long.parseLong(part.trim()));
                }
            }
            evict(seller, offers);
        } catch (NumberFormatException ignored) {
            // 非本格式的消息
        }
    }

    static String key(PreviewSourcingQuery q) {
        String zip = q.shipToZip() == null ? "" : q.shipToZip().trim();
        String zip3 = zip.length() >= 3 ? zip.substring(0, 3) : zip;
        String lines = q.lines().stream()
                .map(l -> l.offerId() + "x"
                        + l.quantity().value().stripTrailingZeros().toPlainString() + "p"
                        + (l.parentOfferId() == null ? "" : l.parentOfferId())
                        + (l.requiredServiceType() == null ? "" : ":" + l.requiredServiceType()))
                .collect(Collectors.joining(","));
        // 中国站按省份选仓（cn-#35）：省份不同结果可能不同；美国站没有区划代码，键不变
        String province = q.shipToRegionCode() != null && q.shipToRegionCode().matches("\\d{6}")
                ? "|p" + q.shipToRegionCode().substring(0, 2)
                : "";
        return q.sellerId() + "|" + zip3 + "|" + lines + province;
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

    void put(PreviewSourcingQuery query, String key, PreviewSourcingResult result) {
        Instant now = clock.instant();
        if (entries.size() >= MAX_ENTRIES) {
            entries.values().removeIf(e -> !now.isBefore(e.expiresAt()));
            if (entries.size() >= MAX_ENTRIES) {
                entries.clear();
            }
        }
        Set<Long> offers = new HashSet<>();
        query.lines().forEach(l -> {
            offers.add(l.offerId());
            if (l.parentOfferId() != null) {
                offers.add(l.parentOfferId());
            }
        });
        Duration ttl = result.allDeliverable() ? TTL : UNDELIVERABLE_TTL;
        entries.put(key, new Entry(result, now.plus(ttl), query.sellerId(), Set.copyOf(offers)));
    }

    /** 清掉该卖家含任一给定 offer 的条目（只清本实例）；返回清掉的条数。 */
    int evict(long sellerId, Collection<Long> offerIds) {
        if (offerIds == null || offerIds.isEmpty()) {
            return 0;
        }
        int before = entries.size();
        entries.values()
                .removeIf(e -> e.sellerId() == sellerId && offerIds.stream().anyMatch(e.offers()::contains));
        return before - entries.size();
    }

    /** 测试与运维用：清空。 */
    void clear() {
        entries.clear();
    }

    int size() {
        return entries.size();
    }
}
