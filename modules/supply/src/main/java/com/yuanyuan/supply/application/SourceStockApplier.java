package com.yuanyuan.supply.application;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.supply.SupplierStockChanged;
import com.yuanyuan.supply.infrastructure.CatalogRepository;
import com.yuanyuan.supply.infrastructure.CatalogRepository.BindingRow;
import com.yuanyuan.supply.infrastructure.CatalogRepository.VariantRow;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * 应用一条货源库存观测（Webhook 推送与定时拉取共用，在调用方事务里）：写 supply_source_stock（更早的观测不覆盖）→ 按各仓合计同步绑定 offer 的
 * 虚拟仓可售数（{@link StockSyncer}；S10 起跳过已下架变体与成本暂停的绑定）→ 发 SupplierStockChanged。
 */
@Component
public class SourceStockApplier {

    private final CatalogRepository catalog;
    private final StockSyncer stock;
    private final SupplySettings settings;
    private final ApplicationEventPublisher events;
    private final IdGenerator ids;
    private final Clock clock;

    public SourceStockApplier(
            CatalogRepository catalog,
            StockSyncer stock,
            SupplySettings settings,
            ApplicationEventPublisher events,
            IdGenerator ids,
            Clock clock) {
        this.catalog = catalog;
        this.stock = stock;
        this.settings = settings;
        this.events = events;
        this.ids = ids;
        this.clock = clock;
    }

    /**
     * @param sourceKey 来源键（收件去重键，或拉取批次键），用于库存同步的请求号
     * @return 同步成功的绑定数；变体未登记时为 -1
     */
    public int apply(
            long supplierId,
            String extVariantId,
            String warehouseCode,
            long available,
            Instant observedAt,
            String sourceKey) {
        Optional<VariantRow> v = catalog.findVariant(supplierId, extVariantId);
        if (v.isEmpty()) {
            return -1;
        }
        Instant now = clock.instant();
        catalog.upsertSourceStock(
                ids.nextId(),
                supplierId,
                v.get().id(),
                warehouseCode == null ? "" : warehouseCode,
                "",
                Math.max(0, available),
                observedAt,
                now);
        long total = catalog.totalAvailable(v.get().id());
        List<BindingRow> bindings = catalog.activeBindingsOfVariant(v.get().id());
        int synced = stock.sync(syncable(v.get(), bindings), total, observedAt, sourceKey);
        events.publishEvent(new SupplierStockChanged(
                DomainEvent.newEventId(),
                extVariantId,
                now,
                supplierId,
                v.get().id(),
                extVariantId,
                total,
                observedAt,
                bindings.stream().map(BindingRow::offerId).distinct().toList(),
                SupplySettings.dropshipIdentity()));
        return synced;
    }

    /**
     * 开关 supply.offer-sync 打开时（S10，platform-spi #317）：已下架的变体与成本暂停的绑定不再同步——它们的虚拟仓已按剩下的可用绑定重算或清零，
     * 再推一次库存不能把仓重新写满。关闭时照旧全部同步。
     */
    private List<BindingRow> syncable(VariantRow v, List<BindingRow> bindings) {
        if (!settings.offerSyncEnabled() || bindings.isEmpty()) {
            return bindings;
        }
        if ("DELISTED".equals(v.status())) {
            return List.of();
        }
        java.util.Set<Long> held =
                catalog.heldBindingIds(bindings.stream().map(BindingRow::id).toList());
        return bindings.stream().filter(b -> !held.contains(b.id())).toList();
    }
}
