package com.yuanyuan.supply.application;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.supply.SupplierCostChanged;
import com.yuanyuan.events.supply.SupplierProductDelisted;
import com.yuanyuan.events.supply.SupplierShipmentDelivered;
import com.yuanyuan.spi.supply.SupplierEvent;
import com.yuanyuan.spi.supply.SupplierOrderRef;
import com.yuanyuan.spi.supply.SupplierOrderStatus;
import com.yuanyuan.supply.domain.PurchaseOrderStatus;
import com.yuanyuan.supply.infrastructure.CatalogRepository;
import com.yuanyuan.supply.infrastructure.CatalogRepository.BindingRow;
import com.yuanyuan.supply.infrastructure.CatalogRepository.ProductRow;
import com.yuanyuan.supply.infrastructure.CatalogRepository.VariantRow;
import com.yuanyuan.supply.infrastructure.InboxRepository.InboxRow;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.PoRow;
import com.yuanyuan.supply.infrastructure.PurchaseShipmentRepository;
import com.yuanyuan.supply.infrastructure.SupplierOrderRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * 收件箱事件分派（在消费事务里）：
 *
 * <ul>
 *   <li>StockChanged → 更新 supply_source_stock → 对已绑定 offer 同步虚拟仓可售数（{@link StockSyncer}）→ 发 SupplierStockChanged；
 *   <li>CostChanged → 成本历史，涨幅超过 supply.cost.pause-threshold 时 SupplierCostChanged(paused = true)；
 *   <li>ProductDelisted → 货源商品 / 变体下架（路由不再选）→ SupplierProductDelisted；
 *   <li>OrderStatusChanged → 推进采购单（受理后的履约中、签收；受理前的变化催提交循环立即续传）；
 *   <li>ShipmentUpdated → 登记发货（{@link ShipmentRecorder}）；OrderSplit → 登记拆出的供应商订单（原单不在其中时置 REPLACED）；
 *   <li>OrderStatusChanged 带旧供应商订单 id（{@link #PREVIOUS_SUPPLIER_ORDER_ID}）→ 旧行置 REPLACED（S5-1）；
 *   <li>Unrecognized → 工单 UNRECOGNIZED_EVENT；ClaimUpdated、WalletChanged 留给 S9（只记录）。
 * </ul>
 *
 * 库存、成本、下架受开关 supply.sync 控制：关闭时只记录不处理。另开 supply.offer-sync（S10）时，下架与成本暂停还会停掉该货源（{@link SourceHold}）。
 */
@Component
public class SupplierEventHandler {

    private static final Logger log = LoggerFactory.getLogger(SupplierEventHandler.class);

    /**
     * 供应商订单 id 变了（S5-1，platform-spi #362）：包在 {@code OrderStatusChanged.ref.attributes} 里带上旧 id，核心把旧行置 REPLACED、
     * 新行继承付款信息、对账改查新 id。与接入包 supply-cj 的 {@code CjCodec} 各写一份（平台不能引用包的类）。
     */
    public static final String PREVIOUS_SUPPLIER_ORDER_ID = "previousSupplierOrderId";

    private final CatalogRepository catalog;
    private final PurchaseOrderRepository pos;
    private final SupplierOrderRepository supplierOrders;
    private final PurchaseShipmentRepository poShipments;
    private final PurchaseOrderWriter writer;
    private final ShipmentRecorder shipments;
    private final SourceStockApplier stockApplier;
    private final SourceHold sourceHold;
    private final SupplyExceptions exceptions;
    private final SupplySettings settings;
    private final ApplicationEventPublisher events;
    private final IdGenerator ids;
    private final Clock clock;
    private final ClaimTracker claimTracker;
    private final WalletService wallets;

    public SupplierEventHandler(
            CatalogRepository catalog,
            PurchaseOrderRepository pos,
            SupplierOrderRepository supplierOrders,
            PurchaseShipmentRepository poShipments,
            PurchaseOrderWriter writer,
            ShipmentRecorder shipments,
            SourceStockApplier stockApplier,
            SourceHold sourceHold,
            SupplyExceptions exceptions,
            SupplySettings settings,
            ApplicationEventPublisher events,
            IdGenerator ids,
            Clock clock,
            ClaimTracker claimTracker,
            WalletService wallets) {
        this.claimTracker = claimTracker;
        this.wallets = wallets;
        this.catalog = catalog;
        this.pos = pos;
        this.supplierOrders = supplierOrders;
        this.poShipments = poShipments;
        this.writer = writer;
        this.shipments = shipments;
        this.stockApplier = stockApplier;
        this.sourceHold = sourceHold;
        this.exceptions = exceptions;
        this.settings = settings;
        this.events = events;
        this.ids = ids;
        this.clock = clock;
    }

    /** @return 处理说明（写进收件箱的 error 列，便于排障；正常为空） */
    public String handle(InboxRow row, List<SupplierEvent> parsed) {
        List<String> notes = new ArrayList<>();
        for (SupplierEvent e : parsed) {
            String note = switch (e) {
                case SupplierEvent.StockChanged s -> settings.syncEnabled() ? stockChanged(row, s) : "sync off";
                case SupplierEvent.CostChanged c -> settings.syncEnabled() ? costChanged(row, c) : "sync off";
                case SupplierEvent.ProductDelisted d -> settings.syncEnabled() ? delisted(row, d) : "sync off";
                case SupplierEvent.OrderStatusChanged o -> orderStatus(row, o);
                case SupplierEvent.ShipmentUpdated s -> shipment(row, s);
                case SupplierEvent.OrderSplit s -> split(row, s);
                case SupplierEvent.Unrecognized u -> {
                    exceptions.open(
                            row.supplierId(),
                            SupplyExceptions.UNRECOGNIZED_EVENT,
                            SupplyExceptions.REF_INBOX,
                            String.valueOf(row.id()),
                            u.type(),
                            u.summary());
                    yield "unrecognized";
                }
                case SupplierEvent.ProductChanged p -> null;
                case SupplierEvent.VariantChanged v -> null;
                case SupplierEvent.ClaimUpdated c ->
                    settings.claimsEnabled() ? claimTracker.onClaimUpdated(row.supplierId(), c) : "claims off";
                case SupplierEvent.WalletChanged w ->
                    settings.walletReconEnabled()
                            ? wallets.onWalletChanged(row.supplierId(), row.connectionId(), w)
                            : "wallet-recon off";
            };
            if (note != null) {
                notes.add(note);
            }
        }
        return notes.isEmpty() ? null : String.join("; ", notes);
    }

    // ---------------------------------------------------------------- 库存、成本、下架

    private String stockChanged(InboxRow row, SupplierEvent.StockChanged s) {
        int synced = 0;
        for (var level : s.levels()) {
            Instant observed = level.observedAt() == null ? s.occurredAt() : level.observedAt();
            synced += Math.max(
                    0,
                    stockApplier.apply(
                            row.supplierId(),
                            level.sourceVariantId(),
                            level.warehouseCode(),
                            level.available(),
                            observed,
                            row.dedupKey()));
        }
        return synced == 0 ? "no bound offer" : null;
    }

    private String costChanged(InboxRow row, SupplierEvent.CostChanged c) {
        Optional<VariantRow> found = catalog.findVariant(row.supplierId(), c.sourceVariantId());
        if (found.isEmpty()) {
            return "unknown variant";
        }
        VariantRow v = found.get();
        Instant now = clock.instant();
        BigDecimal old = v.costAmount();
        BigDecimal neu = c.newCost().amount();
        if (old.compareTo(neu) == 0) {
            return null;
        }
        if (!catalog.updateVariantCost(v.id(), neu, c.newCost().currency().getCurrencyCode(), c.occurredAt(), now)) {
            return "stale cost";
        }
        BigDecimal ratio = SourceCatalogService.ratio(old, neu);
        catalog.insertCostHistory(
                ids.nextId(),
                row.supplierId(),
                v.id(),
                old,
                neu,
                c.newCost().currency().getCurrencyCode(),
                ratio,
                "WEBHOOK",
                row.dedupKey(),
                c.occurredAt(),
                now);
        boolean paused = ratio != null && ratio.compareTo(settings.costPauseThreshold()) > 0;
        if (paused && settings.offerSyncEnabled()) {
            // S10：停掉该货源（暂停绑定、虚拟仓按剩下的可用绑定重算或清零），offer 下架与运营工单由商品模块订阅事件处理
            sourceHold.pauseForCost(v.id(), "hold:" + row.dedupKey());
        }
        events.publishEvent(new SupplierCostChanged(
                DomainEvent.newEventId(),
                v.extVariantId(),
                now,
                row.supplierId(),
                v.id(),
                v.extVariantId(),
                Money.of(old, Currency.getInstance(v.costCurrency())),
                c.newCost(),
                ratio,
                paused,
                catalog.activeBindingsOfVariant(v.id()).stream()
                        .map(BindingRow::offerId)
                        .distinct()
                        .toList(),
                SupplySettings.dropshipIdentity()));
        return null;
    }

    private String delisted(InboxRow row, SupplierEvent.ProductDelisted d) {
        Optional<ProductRow> product = catalog.findProduct(row.supplierId(), d.sourceProductId());
        if (product.isEmpty()) {
            return "unknown product";
        }
        Instant now = clock.instant();
        List<VariantRow> variants = catalog.variantsOf(product.get().id()).stream()
                .filter(v -> d.wholeProduct() || d.sourceVariantIds().contains(v.extVariantId()))
                .toList();
        if (d.wholeProduct()) {
            catalog.markProductDelisted(product.get().id(), now);
        }
        catalog.markVariantsDelisted(variants.stream().map(VariantRow::id).toList(), now);
        if (settings.offerSyncEnabled()) {
            // S10：下架变体的绑定不再可用，虚拟仓按剩下的可用绑定重算或清零（offer 下架由商品模块订阅事件处理）
            sourceHold.stopDelisted(variants.stream().map(VariantRow::id).toList(), "hold:" + row.dedupKey());
        }
        List<Long> offers = variants.stream()
                .flatMap(v -> catalog.activeBindingsOfVariant(v.id()).stream())
                .map(BindingRow::offerId)
                .distinct()
                .toList();
        events.publishEvent(new SupplierProductDelisted(
                DomainEvent.newEventId(),
                d.sourceProductId(),
                now,
                row.supplierId(),
                product.get().id(),
                d.sourceProductId(),
                variants.stream().map(VariantRow::extVariantId).toList(),
                offers,
                SupplySettings.dropshipIdentity()));
        return null;
    }

    // ---------------------------------------------------------------- 订单与发货

    private Optional<PoRow> po(InboxRow row, SupplierOrderRef ref) {
        return pos.findPo(ref.purchaseOrderNo()).filter(p -> p.connectionId().equals(row.connectionId()));
    }

    private String orderStatus(InboxRow row, SupplierEvent.OrderStatusChanged o) {
        Optional<PoRow> found = po(row, o.ref());
        if (found.isEmpty()) {
            return "unknown po";
        }
        PoRow po = found.get();
        Instant now = clock.instant();
        if (o.ref().supplierOrderId() != null && !o.ref().supplierOrderId().isBlank()) {
            supplierOrders.upsertSupplierOrder(
                    ids.nextId(),
                    po.supplierId(),
                    po.id(),
                    o.ref().supplierOrderId(),
                    o.rawStatus(),
                    o.status().name(),
                    null,
                    po.currency(),
                    null,
                    null,
                    now);
            supplierOrders.replaceSupplierOrder(
                    po.id(),
                    o.ref().attributes().get(PREVIOUS_SUPPLIER_ORDER_ID),
                    o.ref().supplierOrderId(),
                    now);
        }
        PurchaseOrderStatus status = PurchaseOrderStatus.valueOf(po.status());
        if (status.inSubmitLoop()) {
            // 受理前的任何变化：让提交循环立即续传，由协议给出结果
            pos.reschedule(po.id(), po.status(), now, now);
            return null;
        }
        switch (o.status()) {
            case IN_FULFILLMENT, PARTIALLY_SHIPPED, SHIPPED -> {
                if (status == PurchaseOrderStatus.ACCEPTED) {
                    writer.move(po, PurchaseOrderStatus.IN_FULFILLMENT, PurchaseOrderWriter.keepLoop(po));
                }
            }
            case DELIVERED -> delivered(po, o.occurredAt());
            case CANCELLED, REJECTED -> {
                if (status == PurchaseOrderStatus.ACCEPTED || status == PurchaseOrderStatus.IN_FULFILLMENT) {
                    exceptions.open(
                            po.supplierId(),
                            SupplyExceptions.SUPPLIER_CANCELLED,
                            SupplyExceptions.REF_PO,
                            po.poNo(),
                            o.status().name(),
                            "supplier cancelled an accepted order");
                }
            }
            default -> {
                // 其余状态不改变采购单
            }
        }
        return null;
    }

    /** 供应商报告签收：已发货的采购单 → DELIVERED，未签收的运单发 SupplierShipmentDelivered。 */
    void delivered(PoRow po, Instant at) {
        if (!PurchaseOrderStatus.SHIPPED.name().equals(po.status())) {
            log.info("purchase order {} reported delivered while {}, ignored", po.poNo(), po.status());
            return;
        }
        Instant now = clock.instant();
        if (!writer.move(
                po,
                PurchaseOrderStatus.DELIVERED,
                PurchaseOrderService.closed(now, "DELIVERED").withDelivered(at))) {
            return;
        }
        for (String tracking : poShipments.markShipmentsDelivered(po.id(), at, now)) {
            events.publishEvent(new SupplierShipmentDelivered(
                    DomainEvent.newEventId(),
                    po.poNo() + ":" + tracking,
                    now,
                    po.deliveryNo(),
                    po.poNo(),
                    po.orderNo(),
                    tracking,
                    at,
                    po.bizCode()));
        }
    }

    private String shipment(InboxRow row, SupplierEvent.ShipmentUpdated s) {
        Optional<PoRow> found = po(row, s.ref());
        if (found.isEmpty()) {
            return "unknown po";
        }
        shipments.record(found.get(), s.ref().supplierOrderId(), s.shipment());
        return null;
    }

    private String split(InboxRow row, SupplierEvent.OrderSplit s) {
        Optional<PoRow> found = po(row, s.original());
        if (found.isEmpty()) {
            return "unknown po";
        }
        PoRow po = found.get();
        Instant now = clock.instant();
        for (SupplierOrderRef part : s.parts()) {
            supplierOrders.upsertSupplierOrder(
                    ids.nextId(),
                    po.supplierId(),
                    po.id(),
                    part.supplierOrderId(),
                    null,
                    SupplierOrderStatus.ACCEPTED.name(),
                    null,
                    po.currency(),
                    null,
                    null,
                    now);
        }
        // 原单不在拆出的订单里：原单不再是活订单，对账改查第一个子单（其余子单经 webhook 得知，#362）
        if (s.parts().stream()
                .noneMatch(p -> p.supplierOrderId().equals(s.original().supplierOrderId()))) {
            supplierOrders.replaceSupplierOrder(
                    po.id(),
                    s.original().supplierOrderId(),
                    s.parts().getFirst().supplierOrderId(),
                    now);
        }
        return null;
    }
}
