package com.yuanyuan.supply.application;

import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.StockLevel;
import com.yuanyuan.spi.supply.SupplierCapability;
import com.yuanyuan.supply.infrastructure.CatalogRepository;
import com.yuanyuan.supply.infrastructure.CatalogRepository.BoundVariant;
import com.yuanyuan.supply.infrastructure.PurchaseOrderQueries;
import com.yuanyuan.supply.infrastructure.SupplierRepository;
import com.yuanyuan.supply.infrastructure.SupplierRepository.ConnectionRow;
import com.yuanyuan.supply.infrastructure.SupplierRepository.SupplierRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 库存拉取（worker supply.stock-pull 每小时；供应链页「库存与成本同步 → 拉」）：声明 STOCK_QUERY 的供应商，已绑定的变体按热度分层——近 7 天
 * 有采购的 offer 每 2 小时、其余每天一次（游标 supply_sync_cursor 的 stock-pull:hot / stock-pull:all）；每批 100 个变体调 {@code queryStock}，
 * 结果按 Webhook 同一路径应用（{@link SourceStockApplier}）。开关 supply.sync；额度用尽（QUOTA_EXHAUSTED）或限流时本连接本轮停止，
 * 下一窗口再来（三档优先级里同步最低：付款 / 下单不受影响）。
 */
@Component
public class StockPuller {

    private static final Logger log = LoggerFactory.getLogger(StockPuller.class);

    static final Duration HOT_EVERY = Duration.ofHours(2);
    static final Duration ALL_EVERY = Duration.ofDays(1);
    static final Duration HOT_WINDOW = Duration.ofDays(7);
    static final int BATCH = 100;
    static final String HOT = "stock-pull:hot";
    static final String ALL = "stock-pull:all";

    private final SupplierRepository suppliers;
    private final CatalogRepository catalog;
    private final PurchaseOrderQueries poQueries;
    private final SourceStockApplier applier;
    private final SupplierCalls calls;
    private final SupplySettings settings;
    private final IdGenerator ids;
    private final Clock clock;
    private final TransactionTemplate tx;

    public StockPuller(
            SupplierRepository suppliers,
            CatalogRepository catalog,
            PurchaseOrderQueries poQueries,
            SourceStockApplier applier,
            SupplierCalls calls,
            SupplySettings settings,
            IdGenerator ids,
            Clock clock,
            PlatformTransactionManager txm) {
        this.suppliers = suppliers;
        this.catalog = catalog;
        this.poQueries = poQueries;
        this.applier = applier;
        this.calls = calls;
        this.settings = settings;
        this.ids = ids;
        this.clock = clock;
        this.tx = new TransactionTemplate(txm);
    }

    /** @return 应用的库存条数 */
    public int runDue() {
        if (!settings.syncEnabled()) {
            return 0;
        }
        Instant now = clock.instant();
        Set<Long> hotOffers = poQueries.offersOrderedSince(now.minus(HOT_WINDOW));
        int applied = 0;
        for (SupplierRow s : suppliers.listSuppliers()) {
            if (!"ACTIVE".equals(s.status())) {
                continue;
            }
            Optional<ConnectionRow> conn = suppliers.firstActiveConnection(s.id());
            if (conn.isEmpty()
                    || !calls.declares(s.providerCode(), conn.get().connectionId(), SupplierCapability.STOCK_QUERY)) {
                continue;
            }
            String connectionId = conn.get().connectionId();
            List<BoundVariant> bound = catalog.activeBindingsOfSupplier(s.id());
            boolean allDue = due(connectionId, ALL, ALL_EVERY, now);
            boolean hotDue = due(connectionId, HOT, HOT_EVERY, now);
            List<String> variants = bound.stream()
                    .filter(b ->
                            allDue || (hotDue && hotOffers.contains(b.binding().offerId())))
                    .map(BoundVariant::extVariantId)
                    .distinct()
                    .toList();
            if (variants.isEmpty()) {
                continue;
            }
            int done = pull(s, connectionId, variants, now);
            if (done < 0) {
                continue;
            }
            applied += done;
            if (allDue) {
                suppliers.markSuccess(ids.nextId(), s.id(), connectionId, ALL, null, now);
            }
            suppliers.markSuccess(ids.nextId(), s.id(), connectionId, HOT, null, now);
        }
        return applied;
    }

    private boolean due(String connectionId, String job, Duration every, Instant now) {
        return suppliers
                .lastSuccess(connectionId, job)
                .map(t -> !t.plus(every).isAfter(now))
                .orElse(true);
    }

    /** @return 应用条数；本轮中止时为 -1 */
    private int pull(SupplierRow s, String connectionId, List<String> variants, Instant now) {
        int applied = 0;
        String batchKey = "pull:" + connectionId + ":" + now.toEpochMilli();
        for (int i = 0; i < variants.size(); i += BATCH) {
            List<String> chunk = variants.subList(i, Math.min(variants.size(), i + BATCH));
            List<StockLevel> levels;
            try {
                levels = calls.call(
                        s.providerCode(),
                        connectionId,
                        null,
                        (p, ctx) -> p.inventory()
                                .orElseThrow(() -> SpiException.unsupported("inventory"))
                                .queryStock(ctx, chunk));
            } catch (SpiException e) {
                log.warn("supply stock pull on {} stopped: {} {}", connectionId, e.kind(), e.getMessage());
                return -1;
            }
            for (StockLevel l : levels) {
                Instant observed = l.observedAt() == null ? now : l.observedAt();
                Integer r = tx.execute(st -> applier.apply(
                        s.id(), l.sourceVariantId(), l.warehouseCode(), l.available(), observed, batchKey));
                applied += r != null && r >= 0 ? 1 : 0;
            }
        }
        return applied;
    }
}
