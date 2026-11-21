package com.yuanyuan.growth.application;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.inventory.StockChanged;
import com.yuanyuan.events.product.OfferChangeType;
import com.yuanyuan.events.product.OfferChanged;
import com.yuanyuan.events.supply.SupplierCostChanged;
import com.yuanyuan.events.supply.SupplierProductDelisted;
import java.util.Set;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 商品不可售联动（平台 SPI 计划 G4 步骤 1；评审页 A6、A7；引流页「发布 SPI 与排期发布 → 商品不可售联动」）：订阅 offer 变更与有货 ⇄ 无货切换，
 * 消费者 {@code growth.offer-availability}（按 eventId 去重，监听器自带新事务）。
 *
 * <ul>
 *   <li>OFF_SHELF / BANNED、{@code StockChanged.inStock = false} → {@link OfferPauseService#unavailable}（再按商品重判，确实不可售才暂停）；
 *   <li>ON_SHELF / UNBANNED、{@code inStock = true} → {@link OfferPauseService#available}（只建议重新排期，不自动恢复）。
 * </ul>
 * 「暂停售卖」没有专门的事件类型（待定 G4-1，开工核对）：商品下架、禁售走 OfferChanged，可售数置 0（含供应链同步虚拟仓可售数）走
 * StockChanged；供应链的成本上涨暂停（{@code SupplierCostChanged.paused}）与供应商下架（{@code SupplierProductDelisted}）在一期没有消费方、
 * 不会让 offer 下架，所以这里也订阅这两个事件，按其 offerIds 对应的商品直接暂停（不按商品重判）；成本恢复（paused = false）按可售给建议。
 * 待审核 offer（productId 为空）跳过。
 * 开关 {@code growth.offer-pause} 关闭时直接返回（不处理、不登记消费，不补算；也不改变其他消费者按事件计数的口径）。
 */
@Component
class OfferAvailabilityListener {

    static final String CONSUMER = "growth.offer-availability";

    private static final Set<OfferChangeType> DOWN = Set.of(OfferChangeType.OFF_SHELF, OfferChangeType.BANNED);
    private static final Set<OfferChangeType> UP = Set.of(OfferChangeType.ON_SHELF, OfferChangeType.UNBANNED);

    private final ConsumedEventGuard guard;
    private final OfferPauseService pauses;
    private final GrowthSettings settings;

    OfferAvailabilityListener(ConsumedEventGuard guard, OfferPauseService pauses, GrowthSettings settings) {
        this.guard = guard;
        this.pauses = pauses;
        this.settings = settings;
    }

    @ApplicationModuleListener
    void on(OfferChanged e) {
        boolean down = DOWN.contains(e.changeType());
        boolean up = UP.contains(e.changeType());
        if ((!down && !up) || e.productId() == null) {
            return;
        }
        if (!settings.offerPauseEnabled() || !guard.firstTime(e.eventId(), CONSUMER)) {
            return;
        }
        if (down) {
            pauses.unavailable(e.productId(), e.changeType().name());
        } else {
            pauses.available(e.productId());
        }
    }

    @ApplicationModuleListener
    void on(SupplierCostChanged e) {
        if (e.offerIds() == null || e.offerIds().isEmpty()) {
            return;
        }
        if (!settings.offerPauseEnabled() || !guard.firstTime(e.eventId(), CONSUMER)) {
            return;
        }
        for (Long pid : pauses.productsOf(e.offerIds())) {
            if (e.paused()) {
                pauses.paused(pid, "COST_PAUSED");
            } else {
                pauses.available(pid);
            }
        }
    }

    @ApplicationModuleListener
    void on(SupplierProductDelisted e) {
        if (e.offerIds() == null || e.offerIds().isEmpty()) {
            return;
        }
        if (!settings.offerPauseEnabled() || !guard.firstTime(e.eventId(), CONSUMER)) {
            return;
        }
        for (Long pid : pauses.productsOf(e.offerIds())) {
            pauses.paused(pid, "SUPPLIER_DELISTED");
        }
    }

    @ApplicationModuleListener
    void on(StockChanged e) {
        if (!settings.offerPauseEnabled() || !guard.firstTime(e.eventId(), CONSUMER)) {
            return;
        }
        if (e.inStock()) {
            pauses.available(e.productId());
        } else {
            pauses.unavailable(e.productId(), "OUT_OF_STOCK");
        }
    }
}
