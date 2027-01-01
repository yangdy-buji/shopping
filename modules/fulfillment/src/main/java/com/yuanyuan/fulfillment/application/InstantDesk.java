package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.fulfillment.PickupRefundRequired;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PostalAddressDto;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.InstantDeskApi;
import com.yuanyuan.fulfillment.api.RiderStatus;
import com.yuanyuan.fulfillment.application.InstantDispatchStore.Locked;
import com.yuanyuan.fulfillment.application.InstantRiders.Change;
import com.yuanyuan.fulfillment.infrastructure.DeliveryItemRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.InstantDispatchRow;
import com.yuanyuan.fulfillment.infrastructure.InstantOrderRow;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 见 {@link InstantDeskApi}（变更 cn-#170）。与服务商的往来在 {@link InstantRiders}。 */
@Component
class InstantDesk implements InstantDeskApi {

    private static final Logger log = LoggerFactory.getLogger(InstantDesk.class);

    static final String SHIP_MODE = InstantDispatchStore.SHIP_MODE;
    /** 门店停止叫骑手的原因码。 */
    private static final String STOPPED_BY_STORE = "STOPPED_BY_STORE";

    private static final int MAX_PACKAGES = 20;
    private static final int NOTE_MAX = 255;
    private static final Set<String> OPEN =
            FulfillmentStore.names(DeliveryStatus.PENDING_INSTANT_PREP, DeliveryStatus.READY_FOR_RIDER);
    private static final Set<String> CONTACTABLE = FulfillmentStore.names(
            DeliveryStatus.PENDING_INSTANT_PREP,
            DeliveryStatus.READY_FOR_RIDER,
            DeliveryStatus.PARTIALLY_SHIPPED,
            DeliveryStatus.SHIPPED);
    private static final String WITH_STATUS =
            "SELECT delivery_no FROM delivery_order WHERE ship_mode = 'INSTANT' AND status ";

    private final FulfillmentStore s;
    private final InstantDispatchStore store;
    private final InstantRiders riders;
    private final ShipmentProgress progress;
    private final InstantDeliveryApi couriers;

    InstantDesk(
            FulfillmentStore s,
            InstantDispatchStore store,
            InstantRiders riders,
            ShipmentProgress progress,
            InstantDeliveryApi couriers) {
        this.s = s;
        this.store = store;
        this.riders = riders;
        this.progress = progress;
        this.couriers = couriers;
    }

    /** 随发货单一起建（{@link FulfillCreator}）。 */
    void create(FulfillCommand cmd, DeliveryOrderRow d, Instant now) {
        InstantOrderRow io = new InstantOrderRow();
        io.id = s.ids.nextId();
        io.deliveryNo = d.deliveryNo;
        io.orderNo = d.orderNo;
        io.sellerId = d.sellerId;
        io.buyerId = d.buyerId;
        io.storeId = cmd.instant().storeId();
        io.storeName = Objects.requireNonNullElse(cmd.instant().storeName(), "");
        io.distanceMeters = cmd.instant().distanceMeters();
        io.expectedReadyAt = s.ldt(cmd.instant().readyAt());
        io.packageCount = 1;
        io.dispatchSeq = 0;
        io.redial = false;
        io.createdAt = s.ldt(now);
        io.updatedAt = io.createdAt;
        store.orders.insert(io);
    }

    @Override
    @Transactional
    public void markReady(DeskCommand cmd, int packageCount) {
        if (packageCount < 1 || packageCount > MAX_PACKAGES) {
            throw invalid("fulfillment.pickupPackageCount", MAX_PACKAGES);
        }
        Locked l = lock(cmd);
        requireOpen(l);
        if (l.waiting()) {
            return; // 重复点击只叫一次
        }
        int n = s.deliveries.update(
                null,
                new UpdateWrapper<DeliveryOrderRow>()
                        .set("status", DeliveryStatus.READY_FOR_RIDER.name())
                        .set("updated_at", s.nowLdt())
                        .setSql("version = version + 1")
                        .eq("delivery_no", l.d().deliveryNo)
                        .eq("status", DeliveryStatus.PENDING_INSTANT_PREP.name()));
        if (n == 0) {
            throw new BizException(CommonError.COMMON_CONFLICT);
        }
        l.io().packageCount = packageCount;
        l.io().readyAt = s.nowLdt();
        l.io().readyBy = cmd.operatorId();
        store.call(l.io());
        log.info("instant delivery ready: delivery={} operator={}", cmd.deliveryNo(), cmd.operatorId());
    }

    @Override
    @Transactional
    public void redial(DeskCommand cmd) {
        Locked l = lock(cmd);
        requireOpen(l);
        requireWaiting(l);
        RiderStatus now = l.rider();
        if (now == null || now.ended()) {
            store.call(l.io());
        } else if (now == RiderStatus.CALLING) {
            l.current().nextActionAt = s.nowLdt();
            store.save(l.current());
        } else if (now.recallable()) {
            l.io().redial = true;
            store.save(l.io());
            store.recall(l.current());
        } else {
            throw notAllowed("callUnknown");
        }
        log.info("instant delivery redial: delivery={} rider={} operator={}", cmd.deliveryNo(), now, cmd.operatorId());
    }

    @Override
    @Transactional
    public void stopRider(DeskCommand cmd) {
        Locked l = lock(cmd);
        requireOpen(l);
        requireWaiting(l);
        RiderStatus now = l.rider();
        if (now == null || now.ended()) {
            return;
        }
        if (now == RiderStatus.CALLING) {
            riders.apply(l, l.current(), Change.failed(STOPPED_BY_STORE));
        } else if (now.recallable()) {
            l.io().redial = false;
            store.save(l.io());
            store.recall(l.current());
        } else {
            throw notAllowed("callUnknown");
        }
        log.info(
                "instant delivery rider stopped: delivery={} rider={} operator={}",
                cmd.deliveryNo(),
                now,
                cmd.operatorId());
    }

    @Override
    @Transactional
    public void confirmNoRider(DeskCommand cmd, String reason) {
        String note = requireNote(reason);
        Locked l = lock(cmd);
        boolean refused = l.rider() != null
                && l.rider().recallable()
                && Attention.RECALL_REFUSED.name().equals(l.io().attention);
        if (l.rider() != RiderStatus.UNKNOWN && !refused) {
            throw notAllowed("notUnknown");
        }
        log.info(
                "instant delivery confirmed without rider: delivery={} operator={}",
                cmd.deliveryNo(),
                cmd.operatorId());
        l.io().refundNote = note;
        riders.apply(l, l.current(), Change.failed("NO_RIDER_CONFIRMED"));
    }

    @Override
    @Transactional
    public void cannotDeliver(DeskCommand cmd, List<Long> unsellableItemIds, String reason) {
        String note = requireNote(reason);
        Locked l = lock(cmd);
        requireOpen(l);
        List<Long> bad = unsellableItemIds == null ? List.of() : unsellableItemIds;
        if (!s.items(l.d().deliveryNo).stream()
                .map(i -> i.itemId)
                .collect(Collectors.toSet())
                .containsAll(bad)) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        l.io().refundRequestedAt = s.nowLdt();
        l.io().refundNote = note;
        l.io().redial = false;
        store.save(l.io());
        // 与自提“无法备货”同一条退款路径；已叫的骑手由拦截时先撤回（InstantDispatchStore.deferCancel）
        s.publish(new PickupRefundRequired(
                DomainEvent.newEventId(),
                l.d().deliveryNo,
                s.now(),
                l.d().orderNo,
                l.d().buyerId,
                l.d().sellerId,
                l.d().deliveryNo,
                PickupDesk.UNAVAILABLE,
                bad,
                s.bizCodeOfDelivery(l.d())));
    }

    @Override
    @Transactional
    public void recordDelivered(DeskCommand cmd, String reason) {
        String note = requireNote(reason);
        Locked l = lock(cmd);
        boolean shipped = DeliveryStatus.SHIPPED.name().equals(l.d().status);
        if (!shipped) {
            requireOpen(l);
            requireWaiting(l);
            if (l.rider() != null && !l.rider().ended()) {
                throw notAllowed("riderActive"); // 先撤回骑手，否则送两遍、付两份钱
            }
            riders.ship(l);
        }
        progress.deliverUntracked(l.d(), s.now());
        l.io().refundNote = note;
        store.attention(l.io(), null);
        store.save(l.io());
        log.info("instant delivery recorded as delivered: delivery={} operator={}", cmd.deliveryNo(), cmd.operatorId());
    }

    /** 售后或争议结束而货还没交给骑手：撤销“已要求退款”的标记，店员可以继续叫骑手。 */
    void resume(String deliveryNo) {
        InstantOrderRow io = store.find(deliveryNo);
        if (io == null || io.refundRequestedAt == null && io.cancelAftersaleNo == null) {
            return;
        }
        Locked l = store.lock(deliveryNo);
        if (!OPEN.contains(l.d().status) || InstantRiders.held(l.d())) {
            return;
        }
        l.io().refundRequestedAt = null;
        l.io().refundNote = null;
        l.io().cancelAftersaleNo = null;
        if (l.waiting() && l.rider() == RiderStatus.CALLING) {
            l.current().nextActionAt = s.nowLdt();
            store.save(l.current());
        }
        store.save(l.io());
    }

    // ================================================================ 查询

    @Override
    @Transactional(readOnly = true)
    public InstantContact contact(long sellerId, String deliveryNo) {
        InstantOrderRow io = owned(sellerId, deliveryNo);
        DeliveryOrderRow d = s.delivery(io.deliveryNo);
        if (!CONTACTABLE.contains(d.status)) {
            throw notAllowed("closed");
        }
        PostalAddressDto a = s.decrypt(d.receiverSnapshot).address();
        return new InstantContact(
                a.name(),
                a.phone(),
                Stream.of(a.state(), a.city(), a.district(), a.street1(), a.street2())
                        .filter(v -> v != null && !v.isBlank())
                        .distinct()
                        .collect(Collectors.joining(" ")));
    }

    @Override
    public RiderView rider(long sellerId, String deliveryNo) {
        InstantOrderRow io = owned(sellerId, deliveryNo);
        InstantDispatchRow r = io.dispatchNo == null
                ? null
                : store.dispatches.selectOne(new QueryWrapper<InstantDispatchRow>().eq("dispatch_no", io.dispatchNo));
        if (r == null
                || r.providerOrderNo == null
                || RiderStatus.valueOf(r.status).ended()) {
            return null;
        }
        InstantDeliveryApi.Delivery found = couriers.query(r.providerOrderNo).delivery();
        InstantDeliveryApi.Rider v = found == null ? null : found.rider();
        return v == null ? null : new RiderView(v.name(), v.phone(), v.longitude(), v.latitude());
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<InstantRow> list(InstantQuery q) {
        PageQuery page = VirtualStore.orFirst(q.page());
        QueryWrapper<InstantOrderRow> w = new QueryWrapper<InstantOrderRow>()
                .eq("seller_id", q.sellerId())
                .eq(q.storeId() != null, "store_id", q.storeId());
        if (q.keyword() != null && !q.keyword().isBlank()) {
            w.eq("order_no", q.keyword().trim());
        }
        switch (Objects.requireNonNullElse(q.tab(), "ALL")) {
            case "PREPARING" ->
                w.inSql("delivery_no", WITH_STATUS + "= 'PENDING_INSTANT_PREP'").orderByAsc("expected_ready_at");
            case "WAITING" ->
                w.inSql("delivery_no", WITH_STATUS + "= 'READY_FOR_RIDER'").orderByAsc("ready_at");
            case "DELIVERING" ->
                w.inSql("delivery_no", WITH_STATUS + "= 'SHIPPED'").orderByAsc("ready_at");
            case "ATTENTION" ->
                w.isNotNull("attention")
                        .and(x -> x.eq("attention", Attention.EXTRA_RIDER.name())
                                .or()
                                .inSql("delivery_no", WITH_STATUS + "IN ('READY_FOR_RIDER', 'SHIPPED')"))
                        .orderByAsc("attention_at");
            case "DONE" -> w.inSql("delivery_no", WITH_STATUS + "= 'DELIVERED'").orderByDesc("updated_at");
            default -> w.orderByDesc("created_at");
        }
        PageResult<InstantOrderRow> rows = VirtualStore.page(store.orders, w.orderByDesc("id"), page);
        List<String> nos = rows.items().stream().map(r -> r.deliveryNo).toList();
        if (nos.isEmpty()) {
            return rows.map(r -> null);
        }
        Map<String, DeliveryOrderRow> ds = s.deliveriesByNo(nos);
        Map<String, List<DeliveryItemRow>> items = s
                .deliveryItems
                .selectList(new QueryWrapper<DeliveryItemRow>()
                        .in("delivery_no", nos)
                        .orderByAsc("id"))
                .stream()
                .collect(Collectors.groupingBy(i -> i.deliveryNo));
        Map<String, List<InstantDispatchRow>> calls = store
                .dispatches
                .selectList(new QueryWrapper<InstantDispatchRow>()
                        .in("delivery_no", nos)
                        .orderByAsc("id"))
                .stream()
                .collect(Collectors.groupingBy(i -> i.deliveryNo));
        return rows.map(r -> row(
                r,
                ds.get(r.deliveryNo),
                items.getOrDefault(r.deliveryNo, List.of()),
                calls.getOrDefault(r.deliveryNo, List.of())));
    }

    private InstantRow row(
            InstantOrderRow io, DeliveryOrderRow d, List<DeliveryItemRow> items, List<InstantDispatchRow> calls) {
        PostalAddressDto to = s.decrypt(d.receiverSnapshot).address();
        InstantDispatchRow last = calls.isEmpty() ? null : calls.getLast();
        BigDecimal cost = calls.stream().map(c -> c.bookedCost).reduce(BigDecimal.ZERO, BigDecimal::add);
        boolean open = CONTACTABLE.contains(d.status);
        boolean attention =
                io.attention != null && (open || Attention.EXTRA_RIDER.name().equals(io.attention));
        return new InstantRow(
                io.deliveryNo,
                io.orderNo,
                io.storeId,
                io.storeName,
                DeliveryStatus.valueOf(d.status),
                io.riderStatus == null ? null : RiderStatus.valueOf(io.riderStatus),
                last == null ? null : last.courier,
                attention ? Attention.valueOf(io.attention) : null,
                attention && last != null ? last.reason : null,
                io.distanceMeters,
                io.packageCount,
                items.stream()
                        .map(i -> new InstantItem(i.itemId, i.title, new Quantity(i.quantity)))
                        .toList(),
                to == null ? null : to.name(),
                to == null ? null : PiiMasker.maskCnMobile(to.phone()),
                FulfillmentStore.instant(io.expectedReadyAt),
                FulfillmentStore.instant(io.readyAt),
                last == null ? null : FulfillmentStore.instant(last.createdAt),
                Money.of(cost, last == null ? SiteContext.currency() : Currency.getInstance(last.currency)),
                io.cancelAftersaleNo != null,
                io.refundRequestedAt != null,
                FulfillmentStore.instant(io.createdAt));
    }

    // ================================================================ 工具

    private InstantOrderRow owned(long sellerId, String deliveryNo) {
        InstantOrderRow io = deliveryNo == null ? null : store.find(deliveryNo);
        if (io == null || io.sellerId != sellerId) {
            throw new BizException(FulfillmentError.FUL_INSTANT_NOT_FOUND);
        }
        return io;
    }

    private Locked lock(DeskCommand cmd) {
        owned(cmd.sellerId(), cmd.deliveryNo());
        return store.lock(cmd.deliveryNo());
    }

    private static void requireOpen(Locked l) {
        if (l.io().refundRequestedAt != null || l.io().cancelAftersaleNo != null) {
            throw notAllowed("refunding");
        }
        if (!OPEN.contains(l.d().status)) {
            throw notAllowed("closed");
        }
        if (l.d().aftersaleHold != null) {
            throw new BizException(FulfillmentError.FUL_AFTERSALE_HOLD);
        }
        if (l.d().disputeHold != null) {
            throw new BizException(FulfillmentError.FUL_DISPUTE_HOLD);
        }
        if (Boolean.TRUE.equals(l.d().riskHold)) {
            throw new BizException(FulfillmentError.FUL_RISK_HOLD);
        }
    }

    private static void requireWaiting(Locked l) {
        if (!l.waiting()) {
            throw notAllowed("notReady");
        }
    }

    private static String requireNote(String reason) {
        if (reason == null || reason.isBlank()) {
            throw invalid("fulfillment.pickupReasonRequired");
        }
        String v = reason.trim();
        return v.length() > NOTE_MAX ? v.substring(0, NOTE_MAX) : v;
    }

    private static BizException invalid(String variant, Object... args) {
        return new BizException(
                CommonError.COMMON_INVALID_ARGUMENT,
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, variant, args));
    }

    private static BizException notAllowed(String variant) {
        return new BizException(
                FulfillmentError.FUL_INSTANT_NOT_ALLOWED,
                MessageText.variant(FulfillmentError.FUL_INSTANT_NOT_ALLOWED, variant));
    }
}
