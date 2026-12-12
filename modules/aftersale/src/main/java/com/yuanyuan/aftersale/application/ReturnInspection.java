package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleAction;
import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.GiftHandling;
import com.yuanyuan.aftersale.api.GiftResult;
import com.yuanyuan.aftersale.api.InspectResult;
import com.yuanyuan.aftersale.api.ReturnMethod;
import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.domain.RestockCondition;
import com.yuanyuan.aftersale.domain.TimeoutRules;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.GiftRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ItemRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.OrderRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ReturnShipmentRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.cs.api.Priority;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 退货到仓验收（从 {@link ReturnFlow} 拆出，iteration-5 #888）。 */
@Component
class ReturnInspection {

    private final AftersaleSupport s;
    private final AftersaleStore store;
    private final TimeoutConfigs timeouts;
    private final RefundFlow refund;
    private final ReshipFlow reships;
    private final AftersaleCloser closer;

    ReturnInspection(
            AftersaleSupport s,
            AftersaleStore store,
            TimeoutConfigs timeouts,
            RefundFlow refund,
            ReshipFlow reships,
            AftersaleCloser closer) {
        this.s = s;
        this.store = store;
        this.timeouts = timeouts;
        this.refund = refund;
        this.reships = reships;
        this.closer = closer;
    }

    /**
     * 到仓验收：MISMATCH → 已拒绝并转客服（首扫已退的由客服追回）；其余按行调低金额、确认赠品是否退回、标记回补（可售 / 残次）后退款，
     * 补发单回补原件后进入补发中。首扫即退的单在退款中或已退款时补验收，只记录结果与回补。
     */
    void inspect(Agg a, ReturnFlow.InspectInput in) {
        OrderRow o = a.o;
        ReturnShipmentRow r = a.shipment;
        boolean waiting = a.status() == AftersaleStatus.WAIT_SELLER_RECEIVE;
        boolean postRefund = Boolean.TRUE.equals(o.refundOnScan)
                && (a.status() == AftersaleStatus.REFUNDING || a.status() == AftersaleStatus.REFUNDED)
                && r != null
                && r.inspectResult == null;
        if (!waiting && !postRefund) {
            throw new BizException(AftersaleError.AFTERSALE_STATE_INVALID);
        }
        if (in.result() == null) {
            throw new BizException(
                    AftersaleError.AFTERSALE_STATE_INVALID,
                    MessageText.variant(AftersaleError.AFTERSALE_STATE_INVALID, "resultRequired"));
        }
        recordInspection(a, in);
        long logId = logInspection(o, in);

        if (in.result() == InspectResult.MISMATCH) {
            rejectMismatch(a, in, waiting, postRefund);
            return;
        }

        settleGifts(a, in, postRefund);
        markRestock(a, in, postRefund);
        if (postRefund) {
            if (a.status() == AftersaleStatus.REFUNDED) {
                refund.restock(a);
            }
            return;
        }
        if (AftersaleType.RESHIP.name().equals(o.type)) {
            refund.restock(a);
            store.move(
                    a,
                    AftersaleStatus.RESHIPPING,
                    null,
                    null,
                    in.actor(),
                    AftersaleAction.RESHIP_APPROVED,
                    null,
                    in.result().name());
            reships.scheduleReship(o.aftersaleNo);
            return;
        }
        // 验收日志已在上面写过（挂凭证）；进入退款中的迁移并入这一行，时间线不再出现两条“验收”（变更 iteration-5 #770）
        refund.start(a, in.actor(), AftersaleAction.INSPECT, in.result().name(), logId);
    }

    /** 写验收结果到退货物流行（没有物流行的先建一行），签收时间缺省取验收时间。 */
    private void recordInspection(Agg a, ReturnFlow.InspectInput in) {
        OrderRow o = a.o;
        ReturnShipmentRow r = a.shipment;
        if (r == null) {
            r = new ReturnShipmentRow();
            r.id = s.id();
            r.aftersaleNo = o.aftersaleNo;
            r.method = o.returnMethod == null ? ReturnMethod.BUYER_SELF.name() : o.returnMethod;
            r.currency = SiteContext.currencyCode();
            r.chargeBuyer = false;
            r.createdAt = s.nowUtc();
            r.updatedAt = r.createdAt;
            store.misc.insertShipment(r);
            r.version = 0;
            r.labelVoided = false;
            a.shipment = r;
        }
        r.inspectResult = in.result().name();
        r.inspectRemark = in.remark() == null ? null : AftersaleStore.truncate(in.remark(), 1000);
        r.inspectorId = in.actor().id();
        r.inspectedAt = s.nowUtc();
        if (r.signedAt == null) {
            r.signedAt = r.inspectedAt;
        }
        r.updatedAt = s.nowUtc();
        store.misc.updateShipment(r);
        r.version++;
    }

    /** 写“验收”日志并挂凭证，返回日志 id（进入退款中的迁移并入这一行）。 */
    private long logInspection(OrderRow o, ReturnFlow.InspectInput in) {
        long logId = store.logId(
                o.aftersaleNo,
                in.actor(),
                AftersaleAction.INSPECT,
                in.result() + (in.remark() == null ? "" : ": " + in.remark()),
                null,
                true);
        if (in.evidenceKeys() != null) {
            for (String k : in.evidenceKeys()) {
                store.addEvidence(o.aftersaleNo, logId, in.actor(), k);
            }
        }
        return logId;
    }

    /** 货不对版：待收货的转已拒绝，首扫已退的只发状态事件；都开客服工单（已退款的 P1 追回）。 */
    private void rejectMismatch(Agg a, ReturnFlow.InspectInput in, boolean waiting, boolean postRefund) {
        OrderRow o = a.o;
        if (waiting) {
            Instant d = timeouts.deadline(o.type, AftersaleStatus.REJECTED.name(), TimeoutRules.ANY, s.now());
            store.move(
                    a,
                    AftersaleStatus.REJECTED,
                    null,
                    d,
                    in.actor(),
                    AftersaleAction.REJECT,
                    "Returned item doesn't match",
                    InspectResult.MISMATCH.name());
        } else {
            s.publisher.publishEvent(store.statusChanged(a, o.status, InspectResult.MISMATCH.name()));
        }
        closer.openCase(
                a,
                "AFTERSALE_TRANSFER",
                postRefund ? "Mismatch after refund, recover funds" : "Return mismatch",
                postRefund ? Priority.P1 : Priority.P2);
    }

    /** 赠品：按是否退回记结果；未退回的改为扣款（已退款的只记结果）。 */
    private void settleGifts(Agg a, ReturnFlow.InspectInput in, boolean postRefund) {
        OrderRow o = a.o;
        for (GiftRow g : a.gifts) {
            if (!GiftResult.PENDING.name().equals(g.result)) {
                continue;
            }
            boolean returned = GiftHandling.RETURN.name().equals(g.handling)
                    && in.giftReturned() != null
                    && Boolean.TRUE.equals(in.giftReturned().get(g.giftItemId));
            if (postRefund) {
                // 已退款：不能再扣，只记结果
                g.result = returned ? GiftResult.RETURNED.name() : GiftResult.DEDUCTED.name();
            } else if (returned) {
                g.result = GiftResult.RETURNED.name();
            } else {
                g.handling = GiftHandling.KEEP_DEDUCT.name();
            }
            store.lines.updateGift(g.id, g.handling, g.result, s.nowUtc());
            if (!returned) {
                store.log(
                        o.aftersaleNo,
                        in.actor(),
                        AftersaleAction.GIFT_DEDUCTED,
                        null,
                        null,
                        "Gift " + g.giftItemId + " not returned",
                        Money.of(g.deductValue, SiteContext.currency()),
                        true);
            }
        }
    }

    /** 各行标记回补（可售 / 残次，留下的赠品行不回补），未退款的按验收调低金额（不得超过核准额）。 */
    private void markRestock(Agg a, ReturnFlow.InspectInput in, boolean postRefund) {
        Set<Long> resellable = in.restockItemIds() == null ? null : new HashSet<>(in.restockItemIds());
        for (ItemRow it : a.items) {
            boolean giftKept = false;
            for (GiftRow g : a.gifts) {
                if (g.giftItemId.equals(it.itemId)
                        && !GiftHandling.RETURN.name().equals(g.handling)) {
                    giftKept = true;
                }
            }
            if (giftKept) {
                continue;
            }
            boolean sellable =
                    resellable != null ? resellable.contains(it.itemId) : in.result() == InspectResult.RESELLABLE;
            it.restock = true;
            it.restockCondition = (sellable ? RestockCondition.RESELLABLE : RestockCondition.DEFECTIVE).name();
            Money lowered =
                    in.inspectedAmounts() == null ? null : in.inspectedAmounts().get(it.itemId);
            if (lowered != null && !postRefund) {
                Money approved = Money.of(
                        it.approvedAmount != null ? it.approvedAmount : it.applyAmount, SiteContext.currency());
                if (lowered.isNegative() || lowered.greaterThan(approved)) {
                    throw new BizException(
                            AftersaleError.AFTERSALE_AMOUNT_EXCEEDED,
                            MessageText.variant(AftersaleError.AFTERSALE_AMOUNT_EXCEEDED, "item", it.itemId));
                }
                it.inspectedAmount = lowered.amount();
            }
            it.updatedAt = s.nowUtc();
            store.lines.updateItem(it);
        }
    }
}
