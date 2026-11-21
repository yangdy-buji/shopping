package com.yuanyuan.supply.application;

import com.yuanyuan.supply.infrastructure.CatalogRepository;
import com.yuanyuan.supply.infrastructure.CatalogRepository.BindingRow;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 停掉 / 恢复一个货源（平台 SPI 计划 S10，设计变更 platform-spi #317；开关 {@code supply.offer-sync}，由调用方判断）。在调用方事务里，
 * 虚拟仓可售数仍只经 {@link StockSyncer}（{@code StockManageApi.syncSupplierAvailable}）写入。
 *
 * <ul>
 *   <li>供应商下架：变体已置 DELISTED，它的启用绑定所在的（offer, 虚拟仓）按剩下的可用绑定重算——同仓还有启用、未暂停、变体在售的备用绑定时
 *       按其中 priority 最小的那个的货源库存同步，没有就清零；
 *   <li>成本上涨暂停：变体的启用绑定置 hold_reason = COST_PAUSED（库存同步从此跳过它们），再同样重算；
 *   <li>恢复（运营处理 COST_PAUSED 工单「重试」）：清除暂停并立即按最近一次货源库存重算，不等下次拉取。重新绑定（{@code BindingApi.bind}）也清除暂停。
 * </ul>
 *
 * 观测时间取「当前时间」与这些绑定货源最近一次库存观测时间的较大者：库存模块丢弃早于上次采纳报文的观测（STALE），用供应商时钟写入的观测不能盖过清零。
 * 请求号由调用方给的来源键派生（收件去重键或工单号），重放时库存返回 DUPLICATE。offer 是否下架由商品模块按清零后的可售判定（它订阅下架与成本事件）。
 */
@Component
public class SourceHold {

    private static final Logger log = LoggerFactory.getLogger(SourceHold.class);

    /** 暂停原因：成本上涨超过 supply.cost.pause-threshold。 */
    public static final String COST_PAUSED = "COST_PAUSED";

    private final CatalogRepository catalog;
    private final StockSyncer stock;
    private final Clock clock;

    public SourceHold(CatalogRepository catalog, StockSyncer stock, Clock clock) {
        this.catalog = catalog;
        this.stock = stock;
        this.clock = clock;
    }

    /** 下架的变体（已置 DELISTED）：停掉它们的启用绑定。@return 重算过的绑定数 */
    public int stopDelisted(Collection<Long> variantIds, String sourceKey) {
        int n = 0;
        for (Long v : variantIds) {
            for (BindingRow b : catalog.activeBindingsOfVariant(v)) {
                recompute(b, sourceKey);
                n++;
            }
        }
        return n;
    }

    /** 成本暂停：暂停变体的启用绑定并重算虚拟仓。@return 本次新暂停的绑定（已暂停的不再重复处理） */
    public List<BindingRow> pauseForCost(long variantId, String sourceKey) {
        List<BindingRow> held = catalog.holdBindingsOfVariant(variantId, COST_PAUSED, clock.instant());
        for (BindingRow b : held) {
            recompute(b, sourceKey);
        }
        if (!held.isEmpty()) {
            log.info("supplier source paused for cost: variant={} bindings={}", variantId, held.size());
        }
        return held;
    }

    /** 恢复：清除变体绑定的暂停，立即按最近一次货源库存重算。@return 恢复的绑定数 */
    public int release(long variantId, String sourceKey) {
        List<BindingRow> released = catalog.releaseBindingsOfVariant(variantId, clock.instant());
        for (BindingRow b : released) {
            if (b.active()) {
                recompute(b, sourceKey);
            }
        }
        log.info("supplier source released: variant={} bindings={}", variantId, released.size());
        return released.size();
    }

    /** 按（offer, 虚拟仓）剩下的可用绑定重算可售：有就按优先的那个同步，没有就清零。 */
    private void recompute(BindingRow changed, String sourceKey) {
        List<BindingRow> usable = catalog.usableBindingsOf(changed.offerId(), changed.warehouseId());
        List<Long> variants = catalog.bindingsOfOffer(changed.offerId()).stream()
                .filter(b -> b.warehouseId() == changed.warehouseId())
                .map(BindingRow::sourceVariantId)
                .distinct()
                .toList();
        Instant now = clock.instant();
        Instant observedAt = catalog.latestStockObservedAt(variants)
                .filter(t -> t.isAfter(now))
                .orElse(now);
        if (usable.isEmpty()) {
            stock.sync(List.of(changed), 0, observedAt, sourceKey);
        } else {
            BindingRow alt = usable.getFirst();
            stock.sync(List.of(alt), catalog.totalAvailable(alt.sourceVariantId()), observedAt, sourceKey);
        }
    }
}
