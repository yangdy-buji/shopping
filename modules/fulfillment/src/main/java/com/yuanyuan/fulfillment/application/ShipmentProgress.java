package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.fulfillment.LineQuantity;
import com.yuanyuan.events.fulfillment.OrderDelivered;
import com.yuanyuan.events.fulfillment.OrderShipped;
import com.yuanyuan.events.fulfillment.PackageDelivered;
import com.yuanyuan.events.fulfillment.PackageLineBrief;
import com.yuanyuan.events.fulfillment.PackageShipped;
import com.yuanyuan.events.fulfillment.ReshipDeliveryShipped;
import com.yuanyuan.events.fulfillment.ReturnToSenderReceived;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.Direction;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.PackageStatus;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.OutboundResult;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ReturnReceiveResult;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ScanOutboundCommand;
import com.yuanyuan.fulfillment.api.TrackStatus;
import com.yuanyuan.fulfillment.domain.ClaimStatus;
import com.yuanyuan.fulfillment.domain.FulfillmentOrderStatus;
import com.yuanyuan.fulfillment.domain.PackageVoidStatus;
import com.yuanyuan.fulfillment.domain.ReturnToSenderReasons;
import com.yuanyuan.fulfillment.infrastructure.DeliveryItemRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentOrderRow;
import com.yuanyuan.fulfillment.infrastructure.PackageItemRow;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import com.yuanyuan.fulfillment.infrastructure.TrackingEventMapper;
import com.yuanyuan.fulfillment.infrastructure.TrackingEventRow;
import com.yuanyuan.inventory.api.StockApi;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 出库与子单进度（履约“扫码出库”“发货确认”）：
 * <ul>
 *   <li>扫码出库按 ship_trigger：SCAN / EITHER 扫码即发货；FIRST_PICKUP 扫码只记 scanned_at，以首条揽收轨迹为发货时点</li>
 *   <li>发货（{@link #shipPackage}）：包裹 LABELED → OUTBOUND（条件更新）、发货单行累加已发数量、同步调库存 ship（幂等键用包裹号，同一行拆多包裹时逐包裹扣减，变更 #46）、
 *       发 PackageShipped；发货单全部发出转 SHIPPED（补发单另发 ReshipDeliveryShipped）；之后重算子单</li>
 *   <li>子单重算（{@link #recompute}）：NORMAL 发货单全部终结（SHIPPED / DELIVERED / INTERCEPTED / CANCELLED）且至少一张已发出 → OrderShipped(allShipped)；
 *       已发出的全部签收 → OrderDelivered。fulfillment_order 的 shipped_event_at / delivered_event_at 条件更新保证各只发一次</li>
 *   <li>扫到轨迹已“退回发件人”的包裹：视为仓库收到退回件，发 ReturnToSenderReceived（售后自动退款或重发）；退回原因按该包裹轨迹判定
 *       （{@link ReturnToSenderReasons}：地址 / 拒收 / 无人领取 / 其他，#394），地址原因售后才提供免费重发（#382）</li>
 * </ul>
 */
@Component
class ShipmentProgress {

    private static final Logger log = LoggerFactory.getLogger(ShipmentProgress.class);

    /** 已交给承运商的包裹状态（含判丢件与找回），用于判断发货单是否全部签收。 */
    private static final java.util.Set<String> CARRIED =
            FulfillmentStore.names(PackageStatus.OUTBOUND, PackageStatus.RECOVERED, PackageStatus.LOST);

    private final FulfillmentStore s;
    private final StockApi stock;
    private final TrackingEventMapper trackingEvents;

    ShipmentProgress(FulfillmentStore s, StockApi stock, TrackingEventMapper trackingEvents) {
        this.s = s;
        this.stock = stock;
        this.trackingEvents = trackingEvents;
    }

    /** 按运单号锁定出库方向的包裹（扫码出库与退回签收共用）。 */
    private PackageRow lockOutboundPackage(ScanOutboundCommand cmd) {
        String tracking = cmd.trackingNo() == null ? "" : cmd.trackingNo().trim();
        PackageRow p = s.packages.selectOne(new QueryWrapper<PackageRow>()
                .eq("tracking_no", tracking)
                .eq("direction", Direction.OUTBOUND.name())
                .eq("seller_id", cmd.sellerId())
                .orderByDesc("id")
                .last("LIMIT 1 FOR UPDATE"));
        if (p == null) {
            throw new BizException(FulfillmentError.FUL_TRACKING_NOT_FOUND);
        }
        return p;
    }

    /**
     * 退回签收（变更 iteration-5 #747）：只收承运商已退回发件人的包裹，发 ReturnToSenderReceived（售后建系统单退款或给买家选重发）；
     * 重复扫描返回 alreadyReceived = true、不重复发事件。其他包裹 FUL_STATE_INVALID（notReturnToSender）。
     */
    @Transactional
    ReturnReceiveResult receiveReturnToSender(ScanOutboundCommand cmd) {
        PackageRow p = lockOutboundPackage(cmd);
        if (!TrackStatus.RETURN_TO_SENDER.name().equals(p.trackStatus)) {
            throw new BizException(
                    FulfillmentError.FUL_STATE_INVALID,
                    MessageText.variant(FulfillmentError.FUL_STATE_INVALID, "notReturnToSender"));
        }
        DeliveryOrderRow d = s.delivery(p.bizNo);
        boolean received = returnedToWarehouse(p, d);
        return new ReturnReceiveResult(p.packageNo, d.deliveryNo, d.orderNo, !received);
    }

    @Transactional
    OutboundResult confirmOutbound(ScanOutboundCommand cmd) {
        PackageRow p = lockOutboundPackage(cmd);
        DeliveryOrderRow d = s.delivery(p.bizNo);
        if (TrackStatus.RETURN_TO_SENDER.name().equals(p.trackStatus)) {
            // 退回件走“退回签收”，不与出库混用（变更 iteration-5 #747）
            throw new BizException(
                    FulfillmentError.FUL_STATE_INVALID,
                    MessageText.variant(FulfillmentError.FUL_STATE_INVALID, "returnToSenderUseReceiving"));
        }
        if (!PackageStatus.LABELED.name().equals(p.status)) {
            if (PackageStatus.VOIDED.name().equals(p.status)) {
                throw new BizException(
                        FulfillmentError.FUL_STATE_INVALID,
                        MessageText.variant(FulfillmentError.FUL_STATE_INVALID, "thisLabelHasBeenVoided"));
            }
            return result(p, d);
        }
        if (d.aftersaleHold != null) {
            throw new BizException(FulfillmentError.FUL_AFTERSALE_HOLD);
        }
        if (Boolean.TRUE.equals(d.riskHold)) {
            throw new BizException(FulfillmentError.FUL_RISK_HOLD);
        }
        if (d.disputeHold != null) {
            throw new BizException(FulfillmentError.FUL_DISPUTE_HOLD);
        }
        if ("FIRST_PICKUP".equals(s.setting(d.sellerId).shipTrigger)) {
            s.packages.update(
                    null,
                    new UpdateWrapper<PackageRow>()
                            .set("scanned_at", s.nowLdt())
                            .set("updated_at", s.nowLdt())
                            .eq("package_no", p.packageNo)
                            .isNull("scanned_at"));
            return result(p, d);
        }
        s.packages.update(
                null,
                new UpdateWrapper<PackageRow>().set("scanned_at", s.nowLdt()).eq("package_no", p.packageNo));
        shipPackage(p.packageNo, s.now());
        return result(s.pkg(p.packageNo), s.delivery(p.bizNo));
    }

    private OutboundResult result(PackageRow p, DeliveryOrderRow d) {
        FulfillmentOrderRow fo =
                s.orders.selectOne(new QueryWrapper<FulfillmentOrderRow>().eq("fulfillment_no", d.fulfillmentNo));
        return new OutboundResult(
                p.packageNo,
                d.deliveryNo,
                d.orderNo,
                DeliveryStatus.valueOf(d.status),
                fo != null && fo.shippedEventAt != null);
    }

    /**
     * 不经承运商交出的包裹（送装服务方提货、门店自提交货、即时配送骑手取货）：按各行未发数量建一个无运单包裹，由调用方接着 {@link #shipPackage}。
     * 已拦截（退款）的数量不计入，没有可发的行时返回 null。
     */
    String insertUntrackedPackage(DeliveryOrderRow d, String key, Instant now) {
        List<DeliveryItemRow> open = s.items(d.deliveryNo).stream()
                .filter(i -> FulfillmentStore.remaining(i).signum() > 0)
                .toList();
        if (open.isEmpty()) {
            return null;
        }
        PackageRow p = new PackageRow();
        p.id = s.ids.nextId();
        p.packageNo = s.nextPackageNo();
        p.direction = Direction.OUTBOUND.name();
        p.bizNo = d.deliveryNo;
        p.orderNo = d.orderNo;
        p.bizCode = s.bizCodeOfDelivery(d);
        p.seq = 1;
        p.sellerId = d.sellerId;
        p.warehouseId = d.warehouseId;
        // 自提单标出来，通知据此不发“已发货”（cn-#144）
        p.serviceLevel = PickupDesk.SHIP_MODE.equals(d.shipMode) ? PickupDesk.SHIP_MODE : null;
        p.trackingEditCount = 0;
        p.costAdjustment = BigDecimal.ZERO;
        p.signatureRequired = false;
        p.chargeBuyer = false;
        p.claimStatus = ClaimStatus.NONE.name();
        p.currency = SiteContext.currencyCode();
        p.status = PackageStatus.LABELED.name();
        p.voidStatus = PackageVoidStatus.NONE.name();
        p.voidAttempts = 0;
        p.trackStatus = TrackStatus.PRE_TRANSIT.name();
        p.signatureObtained = false;
        p.deliveryPhoto = false;
        p.staleAlerted = true;
        p.destZip = d.receiverZip;
        p.idempotencyKey = d.deliveryNo + "#" + key;
        p.version = 0;
        p.createdAt = FulfillmentStore.ldt(now);
        p.updatedAt = p.createdAt;
        s.packages.insert(p);
        for (DeliveryItemRow i : open) {
            PackageItemRow pi = new PackageItemRow();
            pi.id = s.ids.nextId();
            pi.packageNo = p.packageNo;
            pi.itemId = i.itemId;
            pi.quantity = FulfillmentStore.remaining(i);
            s.packageItems.insert(pi);
        }
        return p.packageNo;
    }

    /** 无运单包裹的签收（没有承运商轨迹）：逐包裹记签收、发 PackageDelivered，再判整张发货单签收。 */
    void deliverUntracked(DeliveryOrderRow d, Instant at) {
        for (PackageRow p : s.packagesOf(d.deliveryNo)) {
            if (!PackageStatus.OUTBOUND.name().equals(p.status)
                    || TrackStatus.DELIVERED.name().equals(p.trackStatus)) {
                continue;
            }
            int n = s.packages.update(
                    null,
                    new UpdateWrapper<PackageRow>()
                            .set("track_status", TrackStatus.DELIVERED.name())
                            .set("delivered_at", FulfillmentStore.ldt(at))
                            .set("updated_at", s.nowLdt())
                            .setSql("version = version + 1")
                            .eq("package_no", p.packageNo)
                            // 并发的轨迹回写已签收时不再重复发 PackageDelivered（变更 iteration-5 #852）
                            .eq("status", PackageStatus.OUTBOUND.name())
                            .and(w -> w.isNull("track_status").or().ne("track_status", TrackStatus.DELIVERED.name())));
            if (n == 0) {
                continue;
            }
            s.publish(new PackageDelivered(
                    DomainEvent.newEventId(),
                    p.packageNo,
                    at,
                    d.orderNo,
                    d.buyerId,
                    d.deliveryNo,
                    p.packageNo,
                    s.packageItems(p.packageNo).stream().map(i -> i.itemId).toList(),
                    at,
                    d.bizCode));
        }
        deliveryDeliveredCheck(d.deliveryNo, at);
    }

    /** 包裹发出（扫码或首条揽收）；在调用方事务内。返回 false 表示已发出或不可发出。 */
    boolean shipPackage(String packageNo, Instant at) {
        PackageRow p = s.pkg(packageNo);
        int n = s.packages.update(
                null,
                new UpdateWrapper<PackageRow>()
                        .set("status", PackageStatus.OUTBOUND.name())
                        .set("outbound_at", s.ldt(at))
                        .set("updated_at", s.nowLdt())
                        .setSql("version = version + 1")
                        .eq("package_no", packageNo)
                        .eq("status", PackageStatus.LABELED.name()));
        if (n == 0) {
            return false;
        }
        // 先锁发货单再累加、读取行的已发数量：同一发货单的两个包裹并发发出时，READ_COMMITTED 下各自看不到对方未提交的累加，
        // 会都判成“部分发出”，发货单永远到不了 SHIPPED。加锁顺序：包裹 → 发货单 → 履约单。
        DeliveryOrderRow d = s.deliveryForUpdate(p.bizNo);
        List<PackageItemRow> pis = s.packageItems(packageNo);
        for (PackageItemRow pi : pis) {
            s.deliveryItems.update(
                    null,
                    new UpdateWrapper<DeliveryItemRow>()
                            .setSql("shipped_quantity = shipped_quantity + {0}", pi.quantity)
                            .eq("delivery_no", d.deliveryNo)
                            .eq("item_id", pi.itemId));
        }
        stock.ship(new StockApi.ShipCommand(
                packageNo,
                d.orderNo,
                pis.stream()
                        .map(pi -> new StockApi.ShipLine(pi.itemId, d.warehouseId, new Quantity(pi.quantity)))
                        .toList()));
        // 出库成本（库存 SHIP 流水上的移动加权成本）随 PackageShipped 带给结算确认自营 COGS（变更 iteration-4 #400）
        Map<Long, StockApi.ShippedCost> costs = new HashMap<>();
        for (StockApi.ShippedCost c : stock.shippedCosts(packageNo)) {
            costs.merge(c.itemId(), c, ShipmentProgress::mergeCost);
        }
        List<DeliveryItemRow> items = s.items(d.deliveryNo);
        boolean all = items.stream().allMatch(i -> FulfillmentStore.remaining(i).signum() <= 0);
        LocalDateTime atLdt = s.ldt(at);
        s.deliveries.update(
                null,
                new UpdateWrapper<DeliveryOrderRow>()
                        .set("status", (all ? DeliveryStatus.SHIPPED : DeliveryStatus.PARTIALLY_SHIPPED).name())
                        .set(all, "shipped_at", atLdt)
                        .set("updated_at", s.nowLdt())
                        .setSql("version = version + 1")
                        .eq("delivery_no", d.deliveryNo)
                        .in(
                                "status",
                                FulfillmentStore.names(
                                        DeliveryStatus.PENDING_LABEL,
                                        DeliveryStatus.PENDING_SELLER_SHIP,
                                        DeliveryStatus.PENDING_PROVIDER_PICKUP,
                                        DeliveryStatus.READY_FOR_PICKUP,
                                        DeliveryStatus.READY_FOR_RIDER,
                                        DeliveryStatus.LABELED,
                                        DeliveryStatus.PARTIALLY_SHIPPED)));
        FulfillmentOrderRow fo =
                s.orders.selectOne(new QueryWrapper<FulfillmentOrderRow>().eq("fulfillment_no", d.fulfillmentNo));
        publishShipped(p, d, pis, items, costs, all, at);
        if (fo != null) {
            recompute(d.orderNo);
        }
        return true;
    }

    /** 包裹发出事件 PackageShipped（带行快照，通知买家发货邮件）；补发发货单全部发出时另发 ReshipDeliveryShipped（售后据此结束补发）。 */
    private void publishShipped(
            PackageRow p,
            DeliveryOrderRow d,
            List<PackageItemRow> pis,
            List<DeliveryItemRow> items,
            Map<Long, StockApi.ShippedCost> costs,
            boolean all,
            Instant at) {
        String packageNo = p.packageNo;
        Map<Long, DeliveryItemRow> byId = items.stream().collect(Collectors.toMap(i -> i.itemId, Function.identity()));
        s.publish(new PackageShipped(
                DomainEvent.newEventId(),
                packageNo,
                s.now(),
                d.orderNo,
                d.parentOrderNo,
                d.buyerId,
                d.sellerId,
                d.deliveryNo,
                packageNo,
                p.carrierCode,
                p.serviceLevel,
                p.trackingNo,
                s.trackingUrl(p.carrierCode, p.trackingNo, p.trackingUrl),
                p.estDeliveryFrom,
                p.estDeliveryTo,
                at,
                pis.stream()
                        .map(pi -> {
                            DeliveryItemRow i = byId.get(pi.itemId);
                            StockApi.ShippedCost c = costs.get(pi.itemId);
                            return new PackageLineBrief(
                                    pi.itemId,
                                    i == null ? 0 : i.offerId,
                                    i == null ? 0 : i.productId,
                                    i == null ? "" : i.title,
                                    new Quantity(pi.quantity),
                                    c == null ? null : c.unitCost(),
                                    c == null ? null : c.cost());
                        })
                        .toList(),
                d.bizCode));
        if (all && "RESHIP".equals(d.deliveryType)) {
            s.publish(new ReshipDeliveryShipped(
                    DomainEvent.newEventId(),
                    d.sourceBizNo,
                    s.now(),
                    d.sourceBizNo,
                    d.orderNo,
                    d.buyerId,
                    d.deliveryNo,
                    s.packagesOf(d.deliveryNo).stream()
                            .filter(x ->
                                    PackageStatus.OUTBOUND.name().equals(x.status) || packageNo.equals(x.packageNo))
                            .map(x -> x.trackingNo)
                            .filter(Objects::nonNull)
                            .toList(),
                    d.bizCode));
        }
    }

    /** 同一订单行多条出库流水（多仓）合并：数量相加，成本只加有成本的部分，单位成本按有成本的数量加权。 */
    static StockApi.ShippedCost mergeCost(StockApi.ShippedCost a, StockApi.ShippedCost b) {
        Money cost = a.cost() == null
                ? b.cost()
                : b.cost() == null ? a.cost() : a.cost().plus(b.cost());
        BigDecimal unit;
        if (a.unitCost() == null || b.unitCost() == null) {
            unit = a.unitCost() == null ? b.unitCost() : a.unitCost();
        } else {
            BigDecimal qa = a.quantity().value();
            BigDecimal qb = b.quantity().value();
            unit = a.unitCost().multiply(qa).add(b.unitCost().multiply(qb)).divide(qa.add(qb), 4, RoundingMode.HALF_UP);
        }
        return new StockApi.ShippedCost(
                a.itemId(),
                a.offerId(),
                a.warehouseId(),
                new Quantity(a.quantity().value().add(b.quantity().value())),
                unit,
                cost);
    }

    /** 重算子单：满足即发 OrderShipped(allShipped) / OrderDelivered，各只发一次。在调用方事务内。 */
    void recompute(String orderNo) {
        List<DeliveryOrderRow> normal = normalDeliveries(orderNo);
        if (normal.isEmpty()) {
            return;
        }
        // 先锁履约单再重读发货单：同一子单的两张发货单（多仓拆单）并发发出 / 签收时，各自看不到对方未提交的状态，
        // 两边都判成“未全部完成”，OrderShipped / OrderDelivered 就不会再发。锁后重读保证后提交的一方看到全貌。
        FulfillmentOrderRow fo = s.fulfillmentForUpdate(normal.getFirst().fulfillmentNo);
        if (fo == null) {
            return;
        }
        normal = normalDeliveries(orderNo);
        boolean settled = normal.stream().allMatch(d -> FulfillmentStore.SETTLED.contains(d.status));
        List<DeliveryOrderRow> shipped = normal.stream()
                .filter(d -> d.shippedAt != null
                        && (DeliveryStatus.SHIPPED.name().equals(d.status)
                                || DeliveryStatus.DELIVERED.name().equals(d.status)))
                .toList();
        if (settled && !shipped.isEmpty()) {
            markOrderShipped(orderNo, fo, normal, shipped);
            if (shipped.stream().allMatch(d -> DeliveryStatus.DELIVERED.name().equals(d.status))) {
                markOrderDelivered(orderNo, fo, shipped);
            }
        } else if (settled && shipped.isEmpty()) {
            // 全部拦截或取消：履约单终结（不发 OrderShipped）
            s.orders.update(
                    null,
                    new UpdateWrapper<FulfillmentOrderRow>()
                            .set("status", FulfillmentOrderStatus.FULFILLED.name())
                            .set("fulfilled_at", s.nowLdt())
                            .eq("id", fo.id)
                            .ne("status", FulfillmentOrderStatus.FULFILLED.name()));
        }
    }

    /** 读子单的正常发货单（不含补发等其他类型）。 */
    private List<DeliveryOrderRow> normalDeliveries(String orderNo) {
        return s.deliveriesOf(orderNo).stream()
                .filter(d -> "NORMAL".equals(d.deliveryType))
                .toList();
    }

    /** 条件更新 shipped_event_at（为空才写），抢到的一方发 OrderShipped(allShipped)，发货时间取各发货单最晚。 */
    private void markOrderShipped(
            String orderNo, FulfillmentOrderRow fo, List<DeliveryOrderRow> normal, List<DeliveryOrderRow> shipped) {
        Instant shippedAt = shipped.stream()
                .map(d -> FulfillmentStore.instant(d.shippedAt))
                .max(Comparator.naturalOrder())
                .orElse(s.now());
        int n = s.orders.update(
                null,
                new UpdateWrapper<FulfillmentOrderRow>()
                        .set("shipped_event_at", s.nowLdt())
                        .set("updated_at", s.nowLdt())
                        .eq("id", fo.id)
                        .isNull("shipped_event_at"));
        if (n == 1) {
            s.publish(new OrderShipped(
                    DomainEvent.newEventId(),
                    orderNo,
                    s.now(),
                    orderNo,
                    fo.parentOrderNo,
                    fo.buyerId,
                    fo.sellerId,
                    normal.stream().map(d -> d.deliveryNo).toList(),
                    shippedAt,
                    true,
                    fo.deliveryBy,
                    fo.bizCode));
        }
    }

    /** 已发出的发货单全部签收：条件更新履约单为 FULFILLED（已发过 OrderShipped、未发过 OrderDelivered），抢到的一方发 OrderDelivered。 */
    private void markOrderDelivered(String orderNo, FulfillmentOrderRow fo, List<DeliveryOrderRow> shipped) {
        Instant deliveredAt = shipped.stream()
                .map(d -> FulfillmentStore.instant(d.deliveredAt))
                .filter(Objects::nonNull)
                .max(Comparator.naturalOrder())
                .orElse(s.now());
        int m = s.orders.update(
                null,
                new UpdateWrapper<FulfillmentOrderRow>()
                        .set("delivered_event_at", s.nowLdt())
                        .set("status", FulfillmentOrderStatus.FULFILLED.name())
                        .set("fulfilled_at", s.nowLdt())
                        .eq("id", fo.id)
                        .isNotNull("shipped_event_at")
                        .isNull("delivered_event_at"));
        if (m == 1) {
            s.publish(new OrderDelivered(
                    DomainEvent.newEventId(),
                    orderNo,
                    s.now(),
                    orderNo,
                    fo.parentOrderNo,
                    fo.buyerId,
                    fo.sellerId,
                    deliveredAt,
                    fo.bizCode,
                    s.deliveriesOf(orderNo).stream().anyMatch(d -> PickupDesk.SHIP_MODE.equals(d.shipMode))
                            ? PickupDesk.SHIP_MODE
                            : null));
        }
    }

    /** 包裹签收后：发货单下已发出的包裹全部签收且无未发数量 → DELIVERED。 */
    void deliveryDeliveredCheck(String deliveryNo, Instant at) {
        // 锁发货单后再读兄弟包裹：两个包裹并发签收时各自看不到对方未提交的签收，都判成“未全部签收”，发货单会停在 SHIPPED
        DeliveryOrderRow d = s.deliveryForUpdate(deliveryNo);
        if (!DeliveryStatus.SHIPPED.name().equals(d.status)) {
            return;
        }
        boolean all = s.packagesOf(deliveryNo).stream()
                .filter(p -> CARRIED.contains(p.status))
                .allMatch(p -> TrackStatus.DELIVERED.name().equals(p.trackStatus));
        if (all) {
            s.deliveries.update(
                    null,
                    new UpdateWrapper<DeliveryOrderRow>()
                            .set("status", DeliveryStatus.DELIVERED.name())
                            .set("delivered_at", s.ldt(at))
                            .set("updated_at", s.nowLdt())
                            .setSql("version = version + 1")
                            .eq("delivery_no", deliveryNo)
                            .eq("status", DeliveryStatus.SHIPPED.name()));
            recompute(d.orderNo);
        }
    }

    /**
     * 直发包裹退回发件人（平台 SPI S11，platform-spi #921）：货退回供应商、平台仓不会扫到，承运商轨迹报退回时即登记（等同退回签收），
     * 售后据此退款或给买家选重发。自营包裹仍等仓库“退回签收”。重复到达不重复发事件。
     */
    void registerReturnToSupplier(PackageRow p, DeliveryOrderRow d) {
        if (SupplierShipMode.isSupplier(d) && returnedToWarehouse(p, d)) {
            log.info("dropship package returned to supplier: delivery={} package={}", d.deliveryNo, p.packageNo);
        }
    }

    /** @return 本次是否新登记（已登记过返回 false，不重复发事件） */
    private boolean returnedToWarehouse(PackageRow p, DeliveryOrderRow d) {
        int n = s.packages.update(
                null,
                new UpdateWrapper<PackageRow>()
                        .set("risk_flag", "RTS_RECEIVED")
                        .set("updated_at", s.nowLdt())
                        .eq("package_no", p.packageNo)
                        .and(w -> w.isNull("risk_flag").or().ne("risk_flag", "RTS_RECEIVED")));
        if (n == 0) {
            return false;
        }
        s.publish(new ReturnToSenderReceived(
                DomainEvent.newEventId(),
                p.packageNo,
                s.now(),
                d.orderNo,
                d.deliveryNo,
                p.packageNo,
                d.warehouseId,
                s.packageItems(p.packageNo).stream()
                        .map(pi -> new LineQuantity(pi.itemId, new Quantity(pi.quantity)))
                        .toList(),
                returnReason(p).name(),
                s.bizCodeOfDelivery(d)));
        return true;
    }

    /** 退回原因：按该包裹最近的轨迹（从新到旧）判定（#394，见 {@link ReturnToSenderReasons}）。 */
    ReturnToSenderReasons.Reason returnReason(PackageRow p) {
        if (p.trackingNo == null) {
            return ReturnToSenderReasons.Reason.OTHER;
        }
        List<ReturnToSenderReasons.Point> points = trackingEvents
                .selectList(new QueryWrapper<TrackingEventRow>()
                        .eq("carrier_code", p.carrierCode)
                        .eq("tracking_no", p.trackingNo)
                        .orderByDesc("event_time")
                        .last("LIMIT " + RTS_REASON_LOOKBACK))
                .stream()
                .map(e -> new ReturnToSenderReasons.Point(e.rawCode, e.description))
                .toList();
        return ReturnToSenderReasons.classify(points);
    }

    /** 回看的轨迹条数（退回前的异常扫描通常就在最近几条里）。 */
    static final int RTS_REASON_LOOKBACK = 20;
}
