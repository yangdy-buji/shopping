package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.events.trade.OrderCompleted;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.api.PickupApi;
import com.yuanyuan.trade.api.AutoCompleteHoldReason;
import com.yuanyuan.trade.api.CompleteType;
import com.yuanyuan.trade.api.OperatorType;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.OrderTrigger;
import com.yuanyuan.trade.infrastructure.OrderProgressMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/**
 * 订单完成判定（交易“订单完成判定（买家无确认收货）”；专题“超时与定时任务”：截止时间字段 auto_complete_at + 扫表 + 条件更新）。
 *
 * <ul>
 *   <li>截止时间：OrderShipped（平台配送）= 承诺送达上限（买家业务日末）+ T1，无承诺 = 发货 + 10 天；商家配送等首条揽收，按揽收相对承诺发货的延迟顺延；
 *       OrderDelivered = min(当前, 签收 + T2)；全部暂停解除 = max(当前, 现在 + T4)
 *   <li>暂停原因 auto_complete_hold 与冗余标记 auto_complete_held 同事务维护；任一原因存在即不完成
 *   <li>完成：条件更新 SHIPPED → COMPLETED（held = 0 且截止已到），成功后发 OrderCompleted；影响 0 行说明刚发起售后或已被处理，跳过
 * </ul>
 * 时长都在 sys_config（trade.auto-complete.*）可热调。调用方负责事务（监听器、任务的单单事务）。
 */
@Service
public class OrderCompletionService {

    private final OrderProgressMapper progress;
    private final OrderLines orders;
    private final SysConfig config;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final FulfillmentApi fulfillment;
    private final PickupApi pickups;

    OrderCompletionService(
            OrderProgressMapper progress,
            OrderLines orders,
            SysConfig config,
            ApplicationEventPublisher events,
            Clock clock,
            FulfillmentApi fulfillment,
            PickupApi pickups) {
        this.pickups = pickups;
        this.progress = progress;
        this.orders = orders;
        this.config = config;
        this.events = events;
        this.clock = clock;
        this.fulfillment = fulfillment;
    }

    Duration promiseBuffer() {
        return config.getDuration("trade.auto-complete.promise-buffer", Duration.ofDays(7));
    }

    Duration noPromise() {
        return config.getDuration("trade.auto-complete.no-promise", Duration.ofDays(10));
    }

    Duration afterDelivered() {
        return config.getDuration("trade.auto-complete.after-delivered", Duration.ofDays(7));
    }

    Duration afterResume() {
        return config.getDuration("trade.auto-complete.after-resume", Duration.ofDays(3));
    }

    /** 平台配送发货时的截止时间：承诺送达上限（买家业务日末）+ T1；没有承诺送达范围时发货 + 10 天。 */
    static Instant shippedDeadline(LocalDate promisedTo, Instant shippedAt, Duration buffer, Duration noPromise) {
        if (promisedTo == null) {
            return shippedAt.plus(noPromise);
        }
        return FulfillCommands.endOfDay(promisedTo).plus(buffer);
    }

    /**
     * 商家配送首条揽收：承诺送达上限按揽收相对承诺发货的延迟顺延后 + T1（没有承诺时揽收 + 10 天）。
     */
    static Instant pickedUpDeadline(
            LocalDate promisedTo, Instant promisedShipBy, Instant pickedUpAt, Duration buffer, Duration noPromise) {
        if (promisedTo == null) {
            return pickedUpAt.plus(noPromise);
        }
        Instant latest = FulfillCommands.endOfDay(promisedTo);
        if (promisedShipBy != null && pickedUpAt.isAfter(promisedShipBy)) {
            latest = latest.plus(Duration.between(promisedShipBy, pickedUpAt));
        }
        return latest.plus(buffer);
    }

    // ---------------------------------------------------------------- 暂停

    /** 写入暂停原因（子单为 WAIT_SHIP / SHIPPED 时）；返回是否写入（已完成 / 已关闭返回 false）。幂等。 */
    public boolean pause(String orderNo, AutoCompleteHoldReason reason, String bizNo, String operatorType) {
        // 先锁子单行（变更 iteration-5 #830）：暂停与恢复并发时，恢复删掉最后一条原因、数到 0 之后，暂停插入新原因并置标记，
        // 恢复再把标记清掉——原因表里有记录而计时已恢复，订单会带着未结的售后 / 争议自动完成。锁住后两者串行，标记与原因表一致
        progress.lockOrder(orderNo);
        TradeOrderRow o = orders.requireOrder(orderNo);
        if (!OrderStatus.WAIT_SHIP.name().equals(o.status)
                && !OrderStatus.SHIPPED.name().equals(o.status)) {
            return false;
        }
        LocalDateTime now = now();
        if (progress.insertHold(orderNo, reason.name(), bizNo == null ? "" : bizNo, now) == 1) {
            progress.markHeld(orderNo, now);
            orders.log(
                    orderNo,
                    o.status,
                    o.status,
                    OrderTrigger.PAUSE_AUTO_COMPLETE.name(),
                    operatorType,
                    null,
                    reason + ":" + bizNo,
                    now);
        }
        return true;
    }

    /** 删除对应原因（只解除该 bizNo；bizNo 为空则解除该原因的全部记录），全部解除才恢复计时。幂等。 */
    public void resume(String orderNo, AutoCompleteHoldReason reason, String bizNo, String operatorType) {
        progress.lockOrder(orderNo); // 与 pause 串行，见 pause 的说明
        int removed = bizNo == null
                ? progress.deleteHoldsByReason(orderNo, reason.name())
                : progress.deleteHold(orderNo, reason.name(), bizNo);
        if (removed == 0) {
            return;
        }
        LocalDateTime now = now();
        TradeOrderRow o = orders.order(orderNo);
        if (o != null) {
            orders.log(
                    orderNo,
                    o.status,
                    o.status,
                    OrderTrigger.RESUME_AUTO_COMPLETE.name(),
                    operatorType,
                    null,
                    reason + ":" + bizNo,
                    now);
        }
        if (progress.countHolds(orderNo) == 0) {
            progress.release(orderNo, utc(clock.instant().plus(afterResume())), now);
        }
    }

    // ---------------------------------------------------------------- 完成

    /** 自动完成一单（单单事务内）；返回是否完成。 */
    public boolean completeIfDue(String orderNo) {
        TradeOrderRow o = orders.order(orderNo);
        if (o == null || !OrderStatus.SHIPPED.name().equals(o.status)) {
            return false;
        }
        LocalDateTime now = now();
        CompleteType type;
        if (o.fulfillmentType == FulfillmentType.VOUCHER) {
            // 服务券不按时间完成（专题“虚拟商品与租赁”：全部核销、过期结算或全额退款后完成）：未到终态清掉截止时间
            FulfillmentApi.VirtualOrderState st = fulfillment.virtualState(orderNo);
            if (st == null || !st.settled()) {
                progress.clearAutoComplete(orderNo, now);
                return false;
            }
            type = CompleteType.VIRTUAL_SETTLED;
        } else if (o.fulfillmentType == FulfillmentType.CREDENTIAL) {
            type = CompleteType.ISSUED_PLUS_N;
        } else {
            type = o.deliveredAt != null ? CompleteType.DELIVERED_PLUS_N : CompleteType.PROMISE_PLUS_BUFFER;
        }
        if (progress.completeIfDue(orderNo, type.name(), now) == 0) {
            return false;
        }
        orders.log(
                orderNo,
                OrderStatus.SHIPPED.name(),
                OrderStatus.COMPLETED.name(),
                OrderTrigger.AUTO_COMPLETE.name(),
                OperatorType.SYSTEM.name(),
                null,
                type.name(),
                now);
        publishCompleted(o, type, now);
        return true;
    }

    /**
     * 虚拟子单权益到终态即完成（服务券用完 / 过期结算 / 退完；凭证全部已查看）：读履约交付事实，未到终态或有暂停原因返回 false。
     * 迭代 5 切片 5A，变更 iteration-5 #20。
     */
    public boolean completeVirtualIfSettled(String orderNo) {
        TradeOrderRow o = orders.order(orderNo);
        if (o == null
                || !OrderStatus.SHIPPED.name().equals(o.status)
                || o.fulfillmentType == null
                || o.fulfillmentType == FulfillmentType.PHYSICAL) {
            return false;
        }
        FulfillmentApi.VirtualOrderState st = fulfillment.virtualState(orderNo);
        if (st == null || !st.settled()) {
            return false;
        }
        LocalDateTime now = now();
        if (progress.completeVirtual(orderNo, CompleteType.VIRTUAL_SETTLED.name(), now) == 0) {
            return false;
        }
        orders.log(
                orderNo,
                OrderStatus.SHIPPED.name(),
                OrderStatus.COMPLETED.name(),
                OrderTrigger.AUTO_COMPLETE.name(),
                OperatorType.SYSTEM.name(),
                null,
                CompleteType.VIRTUAL_SETTLED.name(),
                now);
        publishCompleted(o, CompleteType.VIRTUAL_SETTLED, now);
        return true;
    }

    /**
     * 撤销核销（10 分钟窗口内）后权益不再全部到终态：把已完成的子单退回 SHIPPED（变更 iteration-5 #325）。
     * OrderCompleted 对服务券子单没有不可逆的消费方：评价资格不由它生成（#34），收入确认不看它；买家的退款入口、自动完成口径随状态恢复。
     */
    public boolean reopenVirtualIfUnsettled(String orderNo) {
        TradeOrderRow o = orders.order(orderNo);
        if (o == null || !OrderStatus.COMPLETED.name().equals(o.status)) {
            return false;
        }
        FulfillmentApi.VirtualOrderState st = fulfillment.virtualState(orderNo);
        if (st == null || st.settled()) {
            return false;
        }
        LocalDateTime now = now();
        if (progress.reopenVirtual(orderNo, now) == 0) {
            return false;
        }
        orders.log(
                orderNo,
                OrderStatus.COMPLETED.name(),
                OrderStatus.SHIPPED.name(),
                OrderTrigger.VOUCHER_REVERSED.name(),
                OperatorType.SYSTEM.name(),
                null,
                CompleteType.VIRTUAL_SETTLED.name(),
                now);
        return true;
    }

    /** 运营代为完成：同一条件更新（不看截止时间），存在暂停原因时返回 false。 */
    public boolean completeByOps(TradeOrderRow o, long opsId, String reason) {
        LocalDateTime now = now();
        if (progress.completeByOps(o.orderNo, now) == 0) {
            return false;
        }
        orders.log(
                o.orderNo,
                OrderStatus.SHIPPED.name(),
                OrderStatus.COMPLETED.name(),
                OrderTrigger.OPS_COMPLETE.name(),
                OperatorType.OPS.name(),
                opsId,
                reason,
                now);
        publishCompleted(o, CompleteType.OPS, now);
        return true;
    }

    /**
     * 买家确认收货（中国站 §5.11 第 3 条，C4-1a，cn-#40）：同一条件更新（已发货、无暂停原因，不看截止时间），成功后发 OrderCompleted（BUYER_CONFIRMED），
     * 发票、评价邀请、收入确认与自动完成同一口径。有暂停原因（进行中的售后、拒付等）返回 false。调用方负责事务。
     */
    public boolean completeByBuyer(TradeOrderRow o) {
        LocalDateTime now = now();
        if (progress.completeByBuyer(o.orderNo, now) == 0) {
            return false;
        }
        orders.log(
                o.orderNo,
                OrderStatus.SHIPPED.name(),
                OrderStatus.COMPLETED.name(),
                OrderTrigger.BUYER_CONFIRM_RECEIPT.name(),
                OperatorType.BUYER.name(),
                o.userId,
                null,
                now);
        publishCompleted(o, CompleteType.BUYER_CONFIRMED, now);
        return true;
    }

    /** 运营延后完成：截止时间 = max(当前截止, 现在) + d。 */
    public Instant postpone(TradeOrderRow o, long opsId, Duration d, String reason) {
        Instant base = o.autoCompleteAt == null ? clock.instant() : o.autoCompleteAt.toInstant(ZoneOffset.UTC);
        if (base.isBefore(clock.instant())) {
            base = clock.instant();
        }
        Instant at = base.plus(d);
        LocalDateTime now = now();
        if (progress.postpone(o.orderNo, utc(at), now) == 0) {
            return null;
        }
        orders.log(
                o.orderNo,
                o.status,
                o.status,
                OrderTrigger.POSTPONE_COMPLETION.name(),
                OperatorType.OPS.name(),
                opsId,
                reason,
                now);
        return at;
    }

    private void publishCompleted(TradeOrderRow o, CompleteType type, LocalDateTime now) {
        Instant at = now.toInstant(ZoneOffset.UTC);
        // 逾期未取结案的货没有交给买家：事件里写明，商品据此不邀请评价（cn-#149）；子单行上仍是原完成方式
        PickupApi.OrderPickup pickup =
                OrderViews.pickup(o) ? pickups.orders(List.of(o.orderNo)).get(o.orderNo) : null;
        String completeType = pickup != null && pickup.uncollected() ? OrderCompleted.UNCOLLECTED : type.name();
        events.publishEvent(new OrderCompleted(
                UUID.randomUUID().toString(),
                o.orderNo,
                at,
                o.parentOrderNo,
                o.userId,
                o.sellerId,
                completeType,
                at,
                o.deliveryBy,
                o.deliveredAt == null ? null : o.deliveredAt.toInstant(ZoneOffset.UTC),
                OrderEvents.lines(orders.itemsOf(o.orderNo)),
                o.bizCode));
    }

    /** 到期待完成的子单号（按截止时间升序）。 */
    public List<String> due(int limit) {
        return progress.dueAutoComplete(now(), limit);
    }

    LocalDateTime now() {
        return utc(clock.instant());
    }

    static LocalDateTime utc(Instant t) {
        return t == null ? null : LocalDateTime.ofInstant(t, ZoneOffset.UTC);
    }
}
