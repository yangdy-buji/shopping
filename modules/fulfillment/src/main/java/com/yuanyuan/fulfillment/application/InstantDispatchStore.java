package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.InstantDeskApi.Attention;
import com.yuanyuan.fulfillment.api.RiderStatus;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.InstantDispatchMapper;
import com.yuanyuan.fulfillment.infrastructure.InstantDispatchRow;
import com.yuanyuan.fulfillment.infrastructure.InstantOrderMapper;
import com.yuanyuan.fulfillment.infrastructure.InstantOrderRow;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 即时配送单与叫骑手记录的读写（变更 cn-#170），以及取消时要不要先撤回骑手的判断（{@link DeliveryIntercepts} 用，单独放以免循环依赖）。
 * 加锁顺序：发货单 → 即时配送单 → 叫骑手记录。
 */
@Component
class InstantDispatchStore {

    static final String SHIP_MODE = "INSTANT";

    final InstantOrderMapper orders;
    final InstantDispatchMapper dispatches;
    private final FulfillmentStore s;

    InstantDispatchStore(InstantOrderMapper orders, InstantDispatchMapper dispatches, FulfillmentStore s) {
        this.orders = orders;
        this.dispatches = dispatches;
        this.s = s;
    }

    /** 已锁住的一张单；current 为当前这一次叫骑手，没叫过为空。 */
    record Locked(DeliveryOrderRow d, InstantOrderRow io, InstantDispatchRow current) {

        RiderStatus rider() {
            return current == null ? null : RiderStatus.valueOf(current.status);
        }

        boolean waiting() {
            return DeliveryStatus.READY_FOR_RIDER.name().equals(d.status);
        }
    }

    InstantOrderRow find(String deliveryNo) {
        return orders.selectOne(new QueryWrapper<InstantOrderRow>().eq("delivery_no", deliveryNo));
    }

    /** 没有即时配送单返回 null。 */
    Locked lock(String deliveryNo) {
        DeliveryOrderRow d = s.deliveryForUpdate(deliveryNo);
        InstantOrderRow io = orders.selectOne(new QueryWrapper<InstantOrderRow>()
                .eq("delivery_no", deliveryNo)
                .last("FOR UPDATE"));
        return io == null ? null : new Locked(d, io, io.dispatchNo == null ? null : dispatchForUpdate(io.dispatchNo));
    }

    InstantDispatchRow dispatchForUpdate(String dispatchNo) {
        return dispatches.selectOne(new QueryWrapper<InstantDispatchRow>()
                .eq("dispatch_no", dispatchNo)
                .last("FOR UPDATE"));
    }

    /** 换一个新单号叫骑手；真正的请求由 {@link InstantRiders#run} 在事务外发出。 */
    void call(InstantOrderRow io) {
        InstantDispatchRow r = new InstantDispatchRow();
        r.id = s.ids.nextId();
        io.dispatchSeq = io.dispatchSeq + 1;
        r.dispatchNo = io.deliveryNo + "-" + io.dispatchSeq;
        r.deliveryNo = io.deliveryNo;
        r.status = RiderStatus.CALLING.name();
        r.bookedCost = BigDecimal.ZERO;
        r.currency = SiteContext.currencyCode();
        r.waitingSince = s.nowLdt();
        r.nextActionAt = r.waitingSince;
        r.createdAt = r.waitingSince;
        r.updatedAt = r.waitingSince;
        dispatches.insert(r);
        io.dispatchNo = r.dispatchNo;
        io.riderStatus = r.status;
        io.redial = false;
        attention(io, null);
        save(io);
    }

    /** 请服务商撤回骑手；由 {@link InstantRiders#run} 发出。 */
    void recall(InstantDispatchRow r) {
        r.cancelRequestedAt = s.nowLdt();
        r.nextActionAt = r.cancelRequestedAt;
        save(r);
    }

    void attention(InstantOrderRow io, Attention a) {
        String v = a == null ? null : a.name();
        if (v == null || !v.equals(io.attention)) {
            io.attentionAt = v == null ? null : s.nowLdt();
        }
        io.attention = v;
    }

    /**
     * 拦截前调用（发货单已锁）：骑手可能在路上时不能直接退款，记下售后单号、要求撤回骑手并返回 true，拦截结果待定；
     * 还没向服务商发出请求的直接作罢，返回 false 照常拦截。
     */
    boolean deferCancel(String aftersaleNo, List<DeliveryOrderRow> deliveries) {
        for (DeliveryOrderRow d : deliveries) {
            if (!SHIP_MODE.equals(d.shipMode)
                    || !DeliveryStatus.READY_FOR_RIDER.name().equals(d.status)) {
                continue;
            }
            Locked l = lock(d.deliveryNo);
            if (l == null || l.current == null || l.rider().ended()) {
                continue;
            }
            if (l.rider() == RiderStatus.CALLING) {
                l.current.status = RiderStatus.CANCELLED.name();
                l.current.endedAt = s.nowLdt();
                l.current.nextActionAt = null;
                save(l.current);
                l.io.riderStatus = l.current.status;
                attention(l.io, Attention.RIDER_CANCELLED); // 只退了一部分时提醒重叫；整单取消后列表不再提示
                save(l.io);
                continue;
            }
            l.io.cancelAftersaleNo = aftersaleNo;
            l.io.redial = false;
            save(l.io);
            if (l.rider().recallable()) {
                recall(l.current);
            } else {
                // 结果不明或正在请求：有了结果再撤回（InstantRiders），现在还没有服务商单号
                l.current.cancelRequestedAt = s.nowLdt();
                save(l.current);
            }
            return true;
        }
        return false;
    }

    /** 写回可变列；含置空，所以不用 updateById（它跳过 null）。 */
    void save(InstantOrderRow io) {
        orders.update(
                null,
                new UpdateWrapper<InstantOrderRow>()
                        .set("package_count", io.packageCount)
                        .set("ready_at", io.readyAt)
                        .set("ready_by", io.readyBy)
                        .set("dispatch_no", io.dispatchNo)
                        .set("dispatch_seq", io.dispatchSeq)
                        .set("rider_status", io.riderStatus)
                        .set("attention", io.attention)
                        .set("attention_at", io.attentionAt)
                        .set("redial", io.redial)
                        .set("cancel_aftersale_no", io.cancelAftersaleNo)
                        .set("refund_requested_at", io.refundRequestedAt)
                        .set("refund_note", io.refundNote)
                        .set("updated_at", s.nowLdt())
                        .eq("id", io.id));
    }

    void save(InstantDispatchRow r) {
        dispatches.update(
                null,
                new UpdateWrapper<InstantDispatchRow>()
                        .set("status", r.status)
                        .set("provider", r.provider)
                        .set("provider_order_no", r.providerOrderNo)
                        .set("courier", r.courier)
                        .set("quoted_price", r.quotedPrice)
                        .set("cost", r.cost)
                        .set("penalty", r.penalty)
                        .set("booked_cost", r.bookedCost)
                        .set("reason", r.reason)
                        .set("status_at", r.statusAt)
                        .set("waiting_since", r.waitingSince)
                        .set("next_action_at", r.nextActionAt)
                        .set("cancel_requested_at", r.cancelRequestedAt)
                        .set("ended_at", r.endedAt)
                        .set("updated_at", s.nowLdt())
                        .eq("id", r.id));
    }
}
