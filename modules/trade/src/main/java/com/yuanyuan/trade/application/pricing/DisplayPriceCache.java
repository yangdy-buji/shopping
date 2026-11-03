package com.yuanyuan.trade.application.pricing;

import com.yuanyuan.common.cache.LocalCacheInvalidation;
import com.yuanyuan.events.product.PriceChanged;
import com.yuanyuan.events.promotion.PromotionChanged;
import com.yuanyuan.trade.api.PriceCalcApi.DisplayPriceView;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 详情页预估到手价的匿名结果缓存（专题“价格与金额一致性”§6.2；phase1-closeout A9，iteration-4 #332）：只缓存游客（userId 为空）的 DISPLAY 结果，
 * 按 offerId 进程内 60 秒；登录买家的结果含已领券与新客判定，不缓存。
 *
 * <p>失效：价格变化（PriceChanged）清该 offer；营销活动变化（PromotionChanged）清空全部（活动范围可能是类目 / 品牌 / 全场，
 * 按 offer 精确失效需要反查范围，不值得）。事件在提交后处理，再经 {@link LocalCacheInvalidation}（Redis pub/sub）广播给其他实例——
 * Modulith 事件只在发布它的实例上投递。广播丢失时其他实例最多陈旧 60 秒；限时价到点生效没有事件，同样最多 60 秒（展示标注“以结算页为准”）。
 */
@Component
public class DisplayPriceCache {

    static final Duration TTL = Duration.ofSeconds(60);
    static final int MAX_ENTRIES = 50_000;
    static final String TOPIC = "trade.display-price";
    static final String ALL = "*";

    /** @param view 无有效价的 offer 也缓存（view 为空），避免反复计价 */
    private record Entry(Optional<DisplayPriceView> view, Instant expiresAt) {}

    private final Map<Long, Entry> entries = new ConcurrentHashMap<>();
    private final Clock clock;
    private final LocalCacheInvalidation invalidation;

    DisplayPriceCache(Clock clock, LocalCacheInvalidation invalidation) {
        this.clock = clock;
        this.invalidation = invalidation;
        invalidation.subscribe(TOPIC, this::onMessage);
    }

    /** 命中返回缓存结果（Optional.empty() 表示“无有效价”也已缓存）；未命中或过期返回 null。 */
    Optional<DisplayPriceView> get(long offerId) {
        Entry e = entries.get(offerId);
        if (e == null) {
            return null;
        }
        if (!clock.instant().isBefore(e.expiresAt())) {
            entries.remove(offerId, e);
            return null;
        }
        return e.view();
    }

    void put(long offerId, DisplayPriceView view) {
        if (entries.size() >= MAX_ENTRIES) {
            Instant now = clock.instant();
            entries.values().removeIf(x -> !now.isBefore(x.expiresAt()));
            if (entries.size() >= MAX_ENTRIES) {
                entries.clear();
            }
        }
        entries.put(
                offerId, new Entry(Optional.ofNullable(view), clock.instant().plus(TTL)));
    }

    @TransactionalEventListener(fallbackExecution = true)
    void on(PriceChanged e) {
        entries.remove(e.offerId());
        invalidation.broadcast(TOPIC, String.valueOf(e.offerId()));
    }

    @TransactionalEventListener(fallbackExecution = true)
    void on(PromotionChanged e) {
        entries.clear();
        invalidation.broadcast(TOPIC, ALL);
    }

    /** 失效消息：offerId 或 "*"（全部）；格式不对的忽略。 */
    void onMessage(String payload) {
        if (payload == null) {
            return;
        }
        if (ALL.equals(payload)) {
            entries.clear();
            return;
        }
        try {
            entries.remove(Long.parseLong(payload.trim()));
        } catch (NumberFormatException ignored) {
            // 非本格式
        }
    }

    int size() {
        return entries.size();
    }
}
