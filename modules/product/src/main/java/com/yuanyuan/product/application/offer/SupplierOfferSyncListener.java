package com.yuanyuan.product.application.offer;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.supply.SupplierCostChanged;
import com.yuanyuan.events.supply.SupplierProductDelisted;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.inventory.api.StockQueryApi.OfferStockView;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.PriceQueryApi.EffectivePriceQuery;
import com.yuanyuan.product.api.PriceQueryApi.EffectivePriceView;
import com.yuanyuan.product.api.PriceQueryApi.OfferQty;
import com.yuanyuan.supply.api.SupplyExceptionApi;
import com.yuanyuan.supply.api.SupplyExceptionApi.CostPauseReport;
import com.yuanyuan.supply.api.SupplyExceptionApi.OfferCostImpact;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 供应商下架 / 成本暂停联动 offer（平台 SPI 计划 S10，设计变更 platform-spi #317、#318；参照 Shopify 代发应用与亚马逊的做法：货源不可用即停售，
 * 恢复要人确认）。消费者 {@code product.supplier-offer-sync}（按 eventId 去重，监听器自带新事务）。
 *
 * <ul>
 *   <li>{@code SupplierProductDelisted} → 事件里的 offer：没有其他可售来源的下架，原因码 SUPPLIER_DELISTED；
 *   <li>{@code SupplierCostChanged(paused = true)} → 同上，原因码 SUPPLIER_COST_PAUSED，并经供应链开 COST_PAUSED 运营工单（成本变化、现价与建议价、
 *       是否已下架）；{@code paused = false} 不处理（暂停只由运营解除）。
 * </ul>
 *
 * 「其他可售来源」按现有多仓可售判定：供应链在发事件的同一事务里已把该货源对应的虚拟仓清零（同仓有备用绑定时按备用绑定重算），本监听器在提交后执行，
 * {@code StockQueryApi.batchGetStock(..).inStock}（任一启用仓可售 − 安全库存 > 0：自营仓、其他供应商虚拟仓或同仓备用货源）为真就只停该来源、不下架。
 * 恢复不自动上架：货源恢复或成本确认后由运营沿现有上架接口重新上架（前置条件照旧判定）。
 *
 * <p>开关 {@code supply.offer-sync}（与供应链侧同一个，默认关）关闭时直接返回：不处理、不登记消费。
 */
@Component
class SupplierOfferSyncListener {

    private static final Logger log = LoggerFactory.getLogger(SupplierOfferSyncListener.class);

    static final String CONSUMER = "product.supplier-offer-sync";
    static final String FLAG = "supply.offer-sync";
    static final String SUPPLIER_DELISTED = "SUPPLIER_DELISTED";
    static final String SUPPLIER_COST_PAUSED = "SUPPLIER_COST_PAUSED";

    private static final BigDecimal NINETY_NINE = new BigDecimal("0.99");

    private final ConsumedEventGuard guard;
    private final FeatureFlags flags;
    private final OfferShelfService shelf;
    private final StockQueryApi stock;
    private final PriceQueryApi prices;
    private final SupplyExceptionApi supplyExceptions;
    private final Clock clock;

    SupplierOfferSyncListener(
            ConsumedEventGuard guard,
            FeatureFlags flags,
            OfferShelfService shelf,
            StockQueryApi stock,
            PriceQueryApi prices,
            SupplyExceptionApi supplyExceptions,
            Clock clock) {
        this.guard = guard;
        this.flags = flags;
        this.shelf = shelf;
        this.stock = stock;
        this.prices = prices;
        this.supplyExceptions = supplyExceptions;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void on(SupplierProductDelisted e) {
        if (e.offerIds().isEmpty() || !flags.isOn(FLAG) || !guard.firstTime(e.eventId(), CONSUMER)) {
            return;
        }
        Map<Long, Boolean> down = takeDownWithoutOtherSource(e.offerIds(), SUPPLIER_DELISTED);
        log.info("supplier delisted source {}: offers {} off shelf {}", e.bizNo(), e.offerIds(), offIds(down));
    }

    @ApplicationModuleListener
    void on(SupplierCostChanged e) {
        if (!e.paused() || e.offerIds().isEmpty() || !flags.isOn(FLAG) || !guard.firstTime(e.eventId(), CONSUMER)) {
            return;
        }
        Map<Long, Money> current = regularPrices(e.offerIds());
        Map<Long, Boolean> down = takeDownWithoutOtherSource(e.offerIds(), SUPPLIER_COST_PAUSED);
        List<OfferCostImpact> impacts = new ArrayList<>();
        for (Long offerId : e.offerIds().stream().distinct().toList()) {
            Money price = current.get(offerId);
            impacts.add(new OfferCostImpact(
                    offerId,
                    price,
                    suggested(price, e.oldCost(), e.newCost()),
                    Boolean.TRUE.equals(down.get(offerId))));
        }
        boolean opened = supplyExceptions.reportCostPause(new CostPauseReport(
                e.supplierId(),
                e.sourceVariantId(),
                e.extVariantId(),
                e.oldCost(),
                e.newCost(),
                e.changeRatio(),
                impacts));
        log.info(
                "supplier cost paused source {}: offers {} off shelf {}, ticket opened={}",
                e.bizNo(),
                e.offerIds(),
                offIds(down),
                opened);
    }

    /** @return offerId → 本次是否下架 */
    private Map<Long, Boolean> takeDownWithoutOtherSource(List<Long> offerIds, String reason) {
        List<Long> ids = offerIds.stream().distinct().toList();
        Map<Long, Boolean> inStock = stock.batchGetStock(ids).stream()
                .collect(Collectors.toMap(OfferStockView::offerId, OfferStockView::inStock, (a, b) -> a || b));
        Map<Long, Boolean> out = new LinkedHashMap<>();
        for (Long id : ids) {
            boolean otherSource = Boolean.TRUE.equals(inStock.get(id));
            out.put(id, !otherSource && shelf.offShelfBySystem(id, reason));
        }
        return out;
    }

    private Map<Long, Money> regularPrices(List<Long> offerIds) {
        List<OfferQty> items = offerIds.stream()
                .distinct()
                .map(id -> new OfferQty(id, Quantity.ONE))
                .toList();
        return prices.getEffectivePrices(new EffectivePriceQuery(items, clock.instant(), null, null, true)).stream()
                .filter(p -> p.regularPrice() != null)
                .collect(Collectors.toMap(EffectivePriceView::offerId, EffectivePriceView::regularPrice, (a, b) -> a));
    }

    /**
     * 建议售价：保持原加价倍数（现价 × 新成本 ÷ 旧成本），向上取到 .99，且不低于现价。现价或旧成本缺失时为空。成本与售价的币种都须为 USD（一期只有美元）。
     */
    static Money suggested(Money price, Money oldCost, Money newCost) {
        if (price == null
                || oldCost == null
                || newCost == null
                || oldCost.amount().signum() <= 0
                || !price.currency().equals(newCost.currency())) {
            return null;
        }
        BigDecimal raw = price.amount().multiply(newCost.amount()).divide(oldCost.amount(), 4, RoundingMode.HALF_UP);
        BigDecimal candidate = raw.setScale(0, RoundingMode.FLOOR).add(NINETY_NINE);
        if (candidate.compareTo(raw) < 0) {
            candidate = candidate.add(BigDecimal.ONE);
        }
        if (candidate.compareTo(price.amount()) < 0) {
            candidate = price.amount();
        }
        return Money.of(candidate.setScale(2, RoundingMode.UNNECESSARY), price.currency());
    }

    private static List<Long> offIds(Map<Long, Boolean> down) {
        return down.entrySet().stream()
                .filter(Map.Entry::getValue)
                .map(Map.Entry::getKey)
                .collect(Collectors.toList());
    }
}
