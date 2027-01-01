package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.PostalAddress;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.CancelCommand;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.Cancelled;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.Delivery;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.DispatchCommand;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.Dispatched;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.Item;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.Lookup;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.Parcel;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.Quote;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.Quotes;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.Stop;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.unit.Units;
import com.yuanyuan.events.channel.logistics.ChannelInstantDeliveryEvent;
import com.yuanyuan.events.fulfillment.InstantRiderDelayed;
import com.yuanyuan.events.fulfillment.ShippingLabelCharged;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PostalAddressDto;
import com.yuanyuan.fulfillment.api.InstantDeskApi.Attention;
import com.yuanyuan.fulfillment.api.RiderStatus;
import com.yuanyuan.fulfillment.application.InstantDispatchStore.Locked;
import com.yuanyuan.fulfillment.infrastructure.DeliveryItemRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.InstantDispatchRow;
import com.yuanyuan.fulfillment.infrastructure.InstantOrderRow;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.merchant.api.MerchantApi.StoreView;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.Currency;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 即时配送与服务商之间的往来（变更 cn-#170）：任务每 15 秒扫 next_action_at 到期的记录，叫骑手、撤回或查单；服务商的推送经
 * {@link ChannelInstantDeliveryEvent} 进来。两条路都走 {@link #apply}，在一把锁里更新骑手状态并推进发货单。
 *
 * <ul>
 *   <li>请求服务商都在事务之外；发请求前先把状态改成 SENDING，中途崩溃的按“结果不明”处理，不会重复叫骑手
 *   <li>骑手取货（DELIVERING）即出库，送到即签收；状态可以倒退（骑手取消后重新派单），但已取货的发货单不退回
 *   <li>买家取消时先撤回骑手：撤回成功才退款，骑手已取货则取消不成立（转售后）
 * </ul>
 */
@Component
class InstantRiders {

    private static final Logger log = LoggerFactory.getLogger(InstantRiders.class);

    static final String NO_RIDER_MINUTES = "fulfillment.instant.no-rider-minutes";
    static final String MAX_RIDER_COST = "fulfillment.instant.max-rider-cost";
    /** 报价超过上限，不自动叫。 */
    static final String TOO_EXPENSIVE = "TOO_EXPENSIVE";

    /** 再试也不会变的报价结果，直接转门店处理；其余（没有运力等）隔两分钟再问，直到没人接单的提醒。 */
    private static final Set<String> HOPELESS = Set.of(
            "NOT_ENABLED", "STORE_NOT_APPROVED", "OUT_OF_RANGE", "OVERWEIGHT", "ADDRESS_INVALID", "REQUEST_INVALID");

    private static final Duration RETRY = Duration.ofMinutes(1);
    private static final Duration REQUOTE = Duration.ofMinutes(2);
    private static final Duration POLL = Duration.ofMinutes(10);
    private static final Duration STUCK = Duration.ofMinutes(5);

    private final FulfillmentStore s;
    private final InstantDispatchStore store;
    private final InstantDeliveryApi couriers;
    private final MerchantApi merchants;
    private final ShipmentProgress progress;
    private final DeliveryIntercepts intercepts;
    private final ConsumedEventGuard guard;
    private final TransactionTemplate tx;

    InstantRiders(
            FulfillmentStore s,
            InstantDispatchStore store,
            InstantDeliveryApi couriers,
            MerchantApi merchants,
            ShipmentProgress progress,
            DeliveryIntercepts intercepts,
            ConsumedEventGuard guard,
            PlatformTransactionManager txm) {
        this.s = s;
        this.store = store;
        this.couriers = couriers;
        this.merchants = merchants;
        this.progress = progress;
        this.intercepts = intercepts;
        this.guard = guard;
        this.tx = new TransactionTemplate(txm);
    }

    // ================================================================ 任务

    /** 处理到期的叫骑手、撤回与查单，再标出太久没人接单的；每张单互不影响。 */
    int run(int limit) {
        List<InstantDispatchRow> due = store.dispatches.selectList(new QueryWrapper<InstantDispatchRow>()
                .le("next_action_at", s.nowLdt())
                .orderByAsc("next_action_at")
                .last("LIMIT " + limit));
        int n = FulfillmentStore.eachIsolated("instant-rider", due, r -> r.dispatchNo, this::act);
        List<InstantDispatchRow> slow = store.dispatches.selectList(new QueryWrapper<InstantDispatchRow>()
                .isNotNull("next_action_at")
                .in("status", RiderStatus.CALLING.name(), RiderStatus.PENDING.name())
                .le("waiting_since", FulfillmentStore.ldt(s.now().minus(noRiderAfter())))
                .inSql("dispatch_no", "SELECT dispatch_no FROM instant_order WHERE attention IS NULL")
                .orderByAsc("waiting_since")
                .last("LIMIT " + limit));
        return n
                + FulfillmentStore.eachIsolated(
                        "instant-no-rider",
                        slow,
                        r -> r.dispatchNo,
                        r -> tx.executeWithoutResult(t -> noRider(r.deliveryNo, r.dispatchNo)));
    }

    private Duration noRiderAfter() {
        return Duration.ofMinutes(Math.max(1, s.config.getInt(NO_RIDER_MINUTES, 20)));
    }

    private void noRider(String deliveryNo, String dispatchNo) {
        Locked l = store.lock(deliveryNo);
        if (l == null
                || !l.waiting()
                || l.io().attention != null
                || !dispatchNo.equals(l.io().dispatchNo)
                || l.rider() != RiderStatus.CALLING && l.rider() != RiderStatus.PENDING) {
            return;
        }
        store.attention(l.io(), Attention.NO_RIDER);
        store.save(l.io());
        if (l.io().refundRequestedAt == null && l.io().cancelAftersaleNo == null && !held(l.d())) {
            s.publish(new InstantRiderDelayed(
                    DomainEvent.newEventId(),
                    deliveryNo,
                    s.now(),
                    l.io().orderNo,
                    l.io().buyerId,
                    deliveryNo,
                    l.io().storeName,
                    s.bizCodeOfDelivery(l.d())));
        }
        log.warn(
                "instant delivery {} has no rider yet: status={} reason={}", dispatchNo, l.rider(), l.current().reason);
    }

    private void act(InstantDispatchRow r) {
        switch (RiderStatus.valueOf(r.status)) {
            case CALLING -> call(r);
            case SENDING -> tx.executeWithoutResult(t -> lost(r)); // 请求中途进程退出：结果不明
            case PENDING, ACCEPTED, ARRIVED, DELIVERING -> {
                if (r.cancelRequestedAt != null && RiderStatus.valueOf(r.status).recallable()) {
                    recall(r);
                } else {
                    poll(r);
                }
            }
            default -> tx.executeWithoutResult(t -> later(r.dispatchNo, null, null));
        }
    }

    // ================================================================ 叫骑手

    private void call(InstantDispatchRow r) {
        Parcel parcel = tx.execute(t -> parcel(r));
        if (parcel == null) {
            return;
        }
        Quotes quotes = couriers.quote(parcel, List.of());
        if (!quotes.available()) {
            tx.executeWithoutResult(t -> later(r.dispatchNo, RETRY, "QUOTE_UNAVAILABLE"));
            return;
        }
        Quote best = quotes.quotes().stream()
                .filter(q -> q.price() != null)
                .min(Comparator.comparing(q -> q.price().amount()))
                .orElse(null);
        if (best == null) {
            List<String> reasons =
                    quotes.unavailable().stream().map(u -> u.reason()).toList();
            String reason = reasons.stream()
                    .filter(v -> !HOPELESS.contains(v))
                    .findFirst()
                    .orElse(reasons.isEmpty() ? "NO_COURIER" : reasons.getFirst());
            if (HOPELESS.contains(reason)) {
                fail(r.dispatchNo, reason);
            } else {
                tx.executeWithoutResult(t -> later(r.dispatchNo, REQUOTE, reason));
            }
            return;
        }
        if (best.price().amount().compareTo(new BigDecimal(s.config.getString(MAX_RIDER_COST, "50"))) > 0) {
            fail(r.dispatchNo, TOO_EXPENSIVE);
            return;
        }
        String remark = tx.execute(t -> claim(r, best));
        if (remark == null) {
            return;
        }
        Instant sent = s.now();
        Dispatched done = couriers.dispatch(new DispatchCommand(
                r.dispatchNo, parcel, best.courier(), best.quoteRef(), null, remark.isEmpty() ? null : remark));
        tx.executeWithoutResult(t -> answered(r, done, sent));
    }

    /** 还能叫时给出要送的货；订单有暂停的稍后再看，已经不用送的作罢。 */
    private Parcel parcel(InstantDispatchRow r) {
        Locked l = store.lock(r.deliveryNo);
        if (!callable(l, r)) {
            return null;
        }
        StoreView from = merchants.getStores(List.of(l.io().storeId)).stream()
                .findFirst()
                .orElse(null);
        PostalAddressDto to = s.decrypt(l.d().receiverSnapshot).address();
        List<DeliveryItemRow> items = s.items(r.deliveryNo).stream()
                .filter(i -> FulfillmentStore.remaining(i).signum() > 0)
                .toList();
        if (from == null
                || to == null
                || to.longitude() == null
                || from.pickup().place().longitude() == null) {
            apply(l, l.current(), Change.failed("ADDRESS_INVALID"));
            return null;
        }
        return new Parcel(
                new Stop(
                        new PostalAddress(
                                from.name(),
                                null,
                                from.address(),
                                null,
                                from.city(),
                                from.state(),
                                from.zip(),
                                "CN",
                                from.phone(),
                                null,
                                false,
                                from.district(),
                                from.regionCode()),
                        from.pickup().place().longitude(),
                        from.pickup().place().latitude()),
                new Stop(FulfillmentStore.channelAddress(to, null, null), to.longitude(), to.latitude()),
                items.stream().map(InstantRiders::item).toList(),
                weightKg(items),
                null,
                null);
    }

    private boolean callable(Locked l, InstantDispatchRow r) {
        if (l == null || !r.dispatchNo.equals(l.io().dispatchNo) || l.rider() != RiderStatus.CALLING) {
            return false;
        }
        if (!l.waiting() || l.io().refundRequestedAt != null) {
            l.current().nextActionAt = null; // 订单已取消，或门店要求退款：不再叫
            store.save(l.current());
            return false;
        }
        if (held(l.d())) {
            l.current().nextActionAt = FulfillmentStore.ldt(s.now().plus(REQUOTE));
            store.save(l.current());
            return false;
        }
        return true;
    }

    static boolean held(DeliveryOrderRow d) {
        return d.aftersaleHold != null || d.disputeHold != null || Boolean.TRUE.equals(d.riskHold);
    }

    private static Item item(DeliveryItemRow i) {
        int n = FulfillmentStore.remaining(i).setScale(0, RoundingMode.CEILING).intValue();
        Currency c = Currency.getInstance(i.currency);
        BigDecimal unit = i.payAmount == null
                ? BigDecimal.ZERO
                : i.payAmount.divide(i.quantity, c.getDefaultFractionDigits(), RoundingMode.HALF_UP);
        return new Item(i.title == null || i.title.isBlank() ? "商品" : i.title, n, Money.of(unit, c));
    }

    /** 没填重量的商品不计；服务商按整公斤计价，最少报 1 公斤。 */
    private static BigDecimal weightKg(List<DeliveryItemRow> items) {
        BigDecimal pounds = items.stream()
                .map(i -> i.weightLb == null ? BigDecimal.ZERO : i.weightLb.multiply(FulfillmentStore.remaining(i)))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return Units.poundsToGrams(pounds)
                .movePointLeft(3)
                .setScale(2, RoundingMode.HALF_UP)
                .max(BigDecimal.ONE);
    }

    /** 询价期间情况可能变了，重新核对后占用；返回给骑手的备注，不能叫了返回 null。 */
    private String claim(InstantDispatchRow r, Quote q) {
        Locked l = store.lock(r.deliveryNo);
        if (!callable(l, r)) {
            return null;
        }
        InstantDispatchRow c = l.current();
        c.status = RiderStatus.SENDING.name();
        c.courier = q.courier();
        c.quotedPrice = q.price().amount();
        c.reason = null;
        c.nextActionAt = FulfillmentStore.ldt(s.now().plus(STUCK));
        store.save(c);
        l.io().riderStatus = c.status;
        store.save(l.io());
        return l.d().shipRemark == null ? "" : l.d().shipRemark;
    }

    /** 下单的应答；推送可能比应答先到，所以状态只在仍是 SENDING 时改，时间按发出请求时算，不盖掉随后的推送。 */
    private void answered(InstantDispatchRow r, Dispatched done, Instant sent) {
        Locked l = store.lock(r.deliveryNo);
        InstantDispatchRow c = l.current() != null && r.dispatchNo.equals(l.current().dispatchNo)
                ? l.current()
                : store.dispatchForUpdate(r.dispatchNo);
        if (done.provider() != null) {
            c.provider = done.provider();
        }
        if (done.providerOrderNo() != null) {
            c.providerOrderNo = done.providerOrderNo();
        }
        log.info("instant delivery {} call answered: {} reason={}", r.dispatchNo, done.result(), done.reason());
        if (!RiderStatus.SENDING.name().equals(c.status)
                && !RiderStatus.UNKNOWN.name().equals(c.status)) {
            store.save(c);
            return;
        }
        switch (done.result()) {
            case ACCEPTED -> apply(l, c, new Change(RiderStatus.PENDING, null, null, null, null, sent));
            case REJECTED -> apply(l, c, Change.failed(done.reason() == null ? "OTHER" : done.reason()));
            case UNSUPPORTED -> apply(l, c, Change.failed("NOT_ENABLED"));
            case RETRY -> {
                if (c.cancelRequestedAt != null) {
                    apply(l, c, new Change(RiderStatus.CANCELLED, null, null, null, done.reason(), null));
                    return;
                }
                c.status = RiderStatus.CALLING.name();
                c.reason = done.reason();
                c.nextActionAt = FulfillmentStore.ldt(s.now().plus(RETRY));
                store.save(c);
                l.io().riderStatus = c.status;
                store.save(l.io());
            }
            case UNKNOWN -> unknown(l, c);
        }
    }

    private void lost(InstantDispatchRow r) {
        Locked l = store.lock(r.deliveryNo);
        if (l != null && r.dispatchNo.equals(l.io().dispatchNo) && l.rider() == RiderStatus.SENDING) {
            unknown(l, l.current());
        }
    }

    private void unknown(Locked l, InstantDispatchRow c) {
        c.status = RiderStatus.UNKNOWN.name();
        c.nextActionAt = null; // 服务商不支持按我们的单号查，只能等推送或门店核实
        store.save(c);
        if (c.dispatchNo.equals(l.io().dispatchNo)) {
            l.io().riderStatus = c.status;
            store.attention(l.io(), Attention.CALL_UNKNOWN);
            store.save(l.io());
        }
        log.warn("ALERT instant delivery {} call outcome unknown, a rider may be on the way", c.dispatchNo);
    }

    /** @param after 为空表示不用再处理 */
    private void later(String dispatchNo, Duration after, String reason) {
        InstantDispatchRow c = store.dispatchForUpdate(dispatchNo);
        c.nextActionAt = after == null ? null : FulfillmentStore.ldt(s.now().plus(after));
        if (reason != null) {
            c.reason = reason;
        }
        store.save(c);
    }

    private void fail(String dispatchNo, String reason) {
        change(dispatchNo, Change.failed(reason));
    }

    // ================================================================ 撤回与查单

    private void recall(InstantDispatchRow r) {
        InstantOrderRow io = store.find(r.deliveryNo);
        boolean buyer = io.cancelAftersaleNo != null;
        Cancelled c = couriers.cancel(new CancelCommand(
                r.providerOrderNo,
                buyer ? InstantDeliveryApi.By.BUYER : InstantDeliveryApi.By.MERCHANT,
                buyer ? InstantDeliveryApi.CancelReason.CHANGED_MIND : InstantDeliveryApi.CancelReason.TOO_SLOW,
                null));
        log.info("instant delivery {} recall: {} reason={}", r.dispatchNo, c.result(), c.reason());
        switch (c.result()) {
            case CANCELLED ->
                change(
                        r.dispatchNo,
                        new Change(
                                RiderStatus.CANCELLED,
                                null,
                                null,
                                c.penalty(),
                                buyer ? "BUYER_CANCELLED" : "RECALLED",
                                null));
            case UNKNOWN -> tx.executeWithoutResult(t -> later(r.dispatchNo, RETRY, null));
            case REFUSED, UNSUPPORTED -> refused(r, c.reason());
        }
    }

    /** 不肯撤回：多半是骑手已取货，查单以服务商的状态为准；仍没取货的转门店处理，隔一段再试。 */
    private void refused(InstantDispatchRow r, String reason) {
        Lookup found = couriers.query(r.providerOrderNo);
        tx.executeWithoutResult(t -> {
            Locked l = store.lock(r.deliveryNo);
            InstantDispatchRow c = l.current();
            if (c == null || !r.dispatchNo.equals(c.dispatchNo) || !l.rider().recallable()) {
                return;
            }
            Delivery d = found.delivery();
            RiderStatus now = d == null ? null : status(d.status());
            if (now != null && !now.recallable()) {
                apply(l, c, Change.of(d, now));
                return;
            }
            if (now == null && "TOO_LATE".equals(reason)) {
                apply(l, c, Change.of(RiderStatus.DELIVERING));
                return;
            }
            c.reason = reason;
            c.nextActionAt = FulfillmentStore.ldt(s.now().plus(STUCK));
            store.save(c);
            store.attention(l.io(), Attention.RECALL_REFUSED);
            store.save(l.io());
        });
    }

    /** 推送可能丢：隔一段查一次单。 */
    private void poll(InstantDispatchRow r) {
        Lookup found = couriers.query(r.providerOrderNo);
        RiderStatus now =
                found.delivery() == null ? null : status(found.delivery().status());
        if (now == null) {
            tx.executeWithoutResult(t -> later(r.dispatchNo, POLL, null));
        } else {
            change(r.dispatchNo, Change.of(found.delivery(), now));
        }
    }

    // ================================================================ 状态

    /**
     * 服务商那边的变化。
     *
     * @param status 只有费用时为空
     * @param at 服务商记录的时间；主动查单或应答得到的为空，按现在算
     */
    record Change(RiderStatus status, String courier, Money cost, Money penalty, String reason, Instant at) {

        static Change of(RiderStatus status) {
            return new Change(status, null, null, null, null, null);
        }

        static Change failed(String reason) {
            return new Change(RiderStatus.FAILED, null, null, null, reason, null);
        }

        static Change of(Delivery d, RiderStatus status) {
            return new Change(status, d.courier(), d.cost(), d.penalty(), d.reason(), null);
        }
    }

    @ApplicationModuleListener
    void on(ChannelInstantDeliveryEvent e) {
        if (!guard.firstTime(e.eventId(), "fulfillment.instantDelivery")) {
            return;
        }
        InstantDispatchRow r = store.dispatches.selectOne(new QueryWrapper<InstantDispatchRow>()
                .eq(e.deliveryNo() != null, "dispatch_no", e.deliveryNo())
                .eq(e.deliveryNo() == null, "provider_order_no", e.providerOrderNo())
                .last("LIMIT 1"));
        if (r == null) {
            log.warn("instant delivery push for unknown order ignored: {}", e.bizNo());
            return;
        }
        Locked l = store.lock(r.deliveryNo);
        InstantDispatchRow c = current(l, r.dispatchNo);
        if (c.providerOrderNo == null) {
            c.providerOrderNo = e.providerOrderNo();
        }
        if (c.provider == null) {
            c.provider = e.provider();
        }
        apply(l, c, new Change(status(e.status()), e.courier(), e.cost(), e.penalty(), e.reason(), e.statusAt()));
    }

    private static RiderStatus status(String v) {
        return v == null ? null : RiderStatus.valueOf(v);
    }

    private InstantDispatchRow current(Locked l, String dispatchNo) {
        return dispatchNo.equals(l.io().dispatchNo) ? l.current() : store.dispatchForUpdate(dispatchNo);
    }

    private void change(String dispatchNo, Change change) {
        tx.executeWithoutResult(t -> {
            InstantDispatchRow r =
                    store.dispatches.selectOne(new QueryWrapper<InstantDispatchRow>().eq("dispatch_no", dispatchNo));
            Locked l = store.lock(r.deliveryNo);
            apply(l, current(l, dispatchNo), change);
        });
    }

    /** 在调用方事务内，发货单已锁。 */
    void apply(Locked l, InstantDispatchRow c, Change v) {
        if (v.cost() != null) {
            c.cost = v.cost().amount();
        }
        if (v.penalty() != null) {
            c.penalty = v.penalty().amount();
        }
        // 主动问到的结果总是最新；只有推送才可能比已知的更早（两边时钟有差，不能拿本机时间和推送时间比）
        Instant known = c.statusAt == null ? null : FulfillmentStore.instant(c.statusAt);
        Instant at = v.at() != null ? v.at() : known != null && known.isAfter(s.now()) ? known : s.now();
        RiderStatus was = RiderStatus.valueOf(c.status);
        boolean stale = v.status() == null || v.at() != null && known != null && at.isBefore(known);
        // 送到、退回是终点；撤回或失败之后又有骑手接单要照实记，不能当没发生
        boolean settled = was == RiderStatus.DELIVERED
                || was == RiderStatus.RETURNED && v.status() != RiderStatus.DELIVERED
                || was.ended() && v.status() != null && v.status().ended() && was != RiderStatus.RETURNED;
        if (stale || settled) {
            book(l, c);
            store.save(c);
            return;
        }
        RiderStatus now = v.status();
        c.status = now.name();
        c.statusAt = FulfillmentStore.ldt(at);
        c.courier = v.courier() == null ? c.courier : v.courier();
        c.reason = v.reason();
        c.endedAt = now.ended() ? s.nowLdt() : null;
        c.nextActionAt = now.ended()
                ? null
                : c.cancelRequestedAt != null && now.recallable()
                        ? s.nowLdt()
                        : FulfillmentStore.ldt(s.now().plus(POLL));
        if (now == RiderStatus.PENDING && was != RiderStatus.PENDING) {
            c.waitingSince = s.nowLdt();
        }
        book(l, c);
        store.save(c);
        log.info("instant delivery {} rider: {} -> {} reason={}", c.dispatchNo, was, now, c.reason);
        if (!c.dispatchNo.equals(l.io().dispatchNo)) {
            if (!now.ended()) {
                extraRider(l, c);
            }
            return;
        }
        l.io().riderStatus = now.name();
        store.save(l.io());
        advance(l, c, now);
    }

    private void advance(Locked l, InstantDispatchRow c, RiderStatus now) {
        boolean closed = FulfillmentStore.names(DeliveryStatus.INTERCEPTED, DeliveryStatus.CANCELLED)
                .contains(l.d().status);
        if (closed && !now.ended()) {
            extraRider(l, c);
            return;
        }
        switch (now) {
            case ACCEPTED, ARRIVED -> set(l, null);
            case DELIVERING -> pickedUp(l);
            case DELIVERED -> {
                pickedUp(l);
                if (!closed) {
                    progress.deliverUntracked(l.d(), FulfillmentStore.instant(c.statusAt));
                }
            }
            case RETURNED -> set(l, Attention.RETURNED);
            case CANCELLED, FAILED -> gone(l, now);
            default -> {
                // PENDING：重新等骑手，超时由 noRider 提醒；叫骑手的结果已经明确
                if (Attention.CALL_UNKNOWN.name().equals(l.io().attention)) {
                    set(l, null);
                }
            }
        }
    }

    private void set(Locked l, Attention a) {
        store.attention(l.io(), a);
        store.save(l.io());
    }

    /** 骑手取走了货：出库。等着撤回的取消随之不成立。 */
    private void pickedUp(Locked l) {
        if (!l.waiting()) {
            return;
        }
        ship(l);
        String cancelNo = l.io().cancelAftersaleNo;
        l.io().cancelAftersaleNo = null;
        l.io().redial = false;
        set(l, null);
        if (cancelNo != null) {
            intercepts.resolveShelfCheck(cancelNo, false);
        }
    }

    void ship(Locked l) {
        Instant now = s.now();
        String packageNo = progress.insertUntrackedPackage(l.d(), "instant", now);
        if (packageNo == null || !progress.shipPackage(packageNo, now)) {
            throw new IllegalStateException("instant delivery has nothing to ship: " + l.d().deliveryNo);
        }
    }

    /** 骑手没了：货还在门店时，等着的取消成立，要重叫的换单号，否则提醒门店；已经取走的转门店处理。 */
    private void gone(Locked l, RiderStatus now) {
        if (!l.waiting()) {
            if (FulfillmentStore.names(DeliveryStatus.SHIPPED, DeliveryStatus.PARTIALLY_SHIPPED)
                    .contains(l.d().status)) {
                set(l, Attention.FAILED_ON_WAY);
            }
            return;
        }
        String cancelNo = l.io().cancelAftersaleNo;
        if (cancelNo == null && Boolean.TRUE.equals(l.io().redial)) {
            store.call(l.io());
            return;
        }
        l.io().cancelAftersaleNo = null;
        l.io().redial = false;
        set(l, now == RiderStatus.FAILED ? Attention.CALL_FAILED : Attention.RIDER_CANCELLED);
        if (cancelNo != null) {
            intercepts.resolveShelfCheck(cancelNo, true);
        }
    }

    private void extraRider(Locked l, InstantDispatchRow c) {
        set(l, Attention.EXTRA_RIDER);
        log.warn(
                "ALERT instant delivery {} has a rider but is no longer needed, cancel it with the provider",
                c.dispatchNo);
    }

    /** 结束后按差额记物流成本：送出去的记运费与违约金，撤回或失败的只记违约金。之后再来的费用推送补差额。 */
    private void book(Locked l, InstantDispatchRow c) {
        RiderStatus status = RiderStatus.valueOf(c.status);
        if (!status.ended()) {
            return;
        }
        boolean carried = status == RiderStatus.DELIVERED || status == RiderStatus.RETURNED;
        BigDecimal total = (carried && c.cost != null ? c.cost : BigDecimal.ZERO)
                .add(c.penalty == null ? BigDecimal.ZERO : c.penalty);
        BigDecimal diff = total.subtract(c.bookedCost);
        if (diff.signum() == 0) {
            return;
        }
        boolean first = c.bookedCost.signum() == 0;
        c.bookedCost = total;
        Money amount = Money.of(diff, Currency.getInstance(c.currency));
        s.publish(new ShippingLabelCharged(
                DomainEvent.newEventId(),
                c.dispatchNo,
                s.now(),
                c.dispatchNo,
                l.d().orderNo,
                null,
                l.d().sellerId,
                c.provider,
                first ? "PURCHASE" : "ADJUSTMENT",
                amount,
                first ? Money.zero(amount.currency()) : amount,
                s.bizCodeOfDelivery(l.d())));
    }
}
