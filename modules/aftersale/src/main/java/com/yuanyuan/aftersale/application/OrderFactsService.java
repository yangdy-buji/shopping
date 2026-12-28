package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.domain.RefundMath;
import com.yuanyuan.aftersale.domain.RefundMath.LineFacts;
import com.yuanyuan.aftersale.domain.RefundMath.OrderFacts;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.LineTiming;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.PolicySnapshot;
import com.yuanyuan.aftersale.domain.ext.AftersalePolicyExt;
import com.yuanyuan.aftersale.domain.ext.FinalSaleAftersalePolicy;
import com.yuanyuan.aftersale.infrastructure.AftersaleOrderMapper;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.LocalAmountRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.config.api.BizIdentityApi;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.pricing.core.AmountComponent;
import com.yuanyuan.pricing.core.ComponentBalance;
import com.yuanyuan.spi.BizIdentity;
import com.yuanyuan.spi.ext.ExtFacts;
import com.yuanyuan.spi.runtime.ext.ExtensionExecutor;
import com.yuanyuan.trade.api.TradeInternalApi;
import com.yuanyuan.trade.api.TradeInternalApi.ItemForAftersale;
import com.yuanyuan.trade.api.TradeInternalApi.LineBalance;
import com.yuanyuan.trade.api.TradeInternalApi.OrderForAftersaleView;
import com.yuanyuan.trade.api.TradeInternalApi.RefundableView;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * 订单事实（OrderGateway）：交易 getOrderForAftersale / getRefundable 的快照 + 本模块尚未反映到交易退款账本的退款，得到四层上限的输入。
 * 交易按 AftersaleRefunded 异步写退款账本，可能滞后；本模块已成功的退款取两者较大者，退款中的另行扣除（{@link RefundMath#effective}）。
 */
@Component
class OrderFactsService {

    private static final Logger log = LoggerFactory.getLogger(OrderFactsService.class);
    private static final String REFUNDED = "REFUNDED";
    private static final ExtensionExecutor STANDARD_EXTENSIONS = ExtensionExecutor.of(new FinalSaleAftersalePolicy());

    private final TradeInternalApi trade;
    private final PaymentApi payment;
    private final AftersaleOrderMapper orders;

    private final ExtensionExecutor extensions;

    OrderFactsService(
            TradeInternalApi trade, PaymentApi payment, AftersaleOrderMapper orders, ExtensionExecutor extensions) {
        this.trade = trade;
        this.payment = payment;
        this.orders = orders;
        this.extensions = extensions;
    }

    /** 一张子单的售后上下文。 */
    record OrderContext(
            OrderForAftersaleView order,
            RefundableView refundable,
            Map<Long, ItemForAftersale> items,
            Map<Long, LineFacts> lines,
            OrderFacts facts) {

        ItemForAftersale item(long itemId) {
            ItemForAftersale it = items.get(itemId);
            if (it == null) {
                throw new BizException(
                        AftersaleError.AFTERSALE_ORDER_NOT_FOUND,
                        MessageText.variant(AftersaleError.AFTERSALE_ORDER_NOT_FOUND, "item", itemId));
            }
            return it;
        }

        LineFacts line(long itemId) {
            LineFacts l = lines.get(itemId);
            if (l == null) {
                throw new BizException(
                        AftersaleError.AFTERSALE_ORDER_NOT_FOUND,
                        MessageText.variant(AftersaleError.AFTERSALE_ORDER_NOT_FOUND, "item", itemId));
            }
            return l;
        }

        LineTiming timing(long itemId) {
            ItemForAftersale it = item(itemId);
            return new LineTiming(order.paidAt(), it.shippedAt(), it.signedAt(), order.completedAt());
        }
    }

    /**
     * @param excludeAftersaleNo 计算时排除的售后单（本单自己的退款中金额不算“其他已退”）；新建时传空串
     * @param withPayment 是否查询支付单可退（第 4 层预检；只在试算与发起退款前需要）
     */
    OrderContext load(String orderNo, String excludeAftersaleNo, boolean withPayment) {
        OrderForAftersaleView order = fetchOrder(orderNo);
        RefundableView refundable = trade.getRefundable(orderNo);
        String exclude = excludeAftersaleNo == null ? "" : excludeAftersaleNo;
        Map<Long, ItemForAftersale> items = new LinkedHashMap<>();
        for (ItemForAftersale it : order.items()) {
            items.put(it.itemId(), it);
        }

        LocalRefunds local = localRefunds(orderNo, exclude);

        Map<Long, LineFacts> lines = lineFacts(refundable, local);
        List<ComponentBalance> freight =
                refundable.freight() == null || refundable.freight().components() == null
                        ? List.of()
                        : RefundMath.effective(
                                refundable.freight().components(),
                                local.splitSucceeded().getOrDefault(0L, Map.of()),
                                local.splitInFlight().getOrDefault(0L, Map.of()));
        Money orderRefunded = RefundMath.max(refundable.orderRefunded(), local.orderSucceeded())
                .plus(local.orderInFlight());
        Money payRefundable = withPayment ? paymentRefundable(refundable.parentOrderNo()) : null;
        OrderFacts facts = new OrderFacts(refundable.orderPay(), orderRefunded, freight, payRefundable);
        return new OrderContext(order, refundable, items, lines, facts);
    }

    /** 本模块的退款汇总：行金额与件数（[已成功, 退款中]）、组件拆分（已成功 / 退款中）、子单总额（已成功 / 退款中）。 */
    private record LocalRefunds(
            Map<Long, Money[]> lineAmounts,
            Map<Long, Quantity[]> lineQty,
            Map<Long, Map<String, Money>> splitSucceeded,
            Map<Long, Map<String, Money>> splitInFlight,
            Money orderSucceeded,
            Money orderInFlight) {}

    /** 查交易的售后订单快照；查不到或交易报错时抛订单不存在。 */
    private OrderForAftersaleView fetchOrder(String orderNo) {
        OrderForAftersaleView order;
        try {
            order = trade.getOrderForAftersale(orderNo, List.of());
        } catch (BizException e) {
            throw new BizException(
                    AftersaleError.AFTERSALE_ORDER_NOT_FOUND,
                    MessageText.variant(AftersaleError.AFTERSALE_ORDER_NOT_FOUND, "order", orderNo));
        }
        if (order == null) {
            throw new BizException(
                    AftersaleError.AFTERSALE_ORDER_NOT_FOUND,
                    MessageText.variant(AftersaleError.AFTERSALE_ORDER_NOT_FOUND, "order", orderNo));
        }
        return order;
    }

    /** 读本模块的退款（行金额与件数、组件拆分、子单总额），按 REFUNDED / REFUNDING 分开。 */
    private LocalRefunds localRefunds(String orderNo, String exclude) {
        // 本模块的退款（行金额与件数、组件拆分、子单总额），按 REFUNDED / REFUNDING 分开
        Map<Long, Money[]> lineAmounts = new HashMap<>(); // [succeeded, inflight]
        Map<Long, Quantity[]> lineQty = new HashMap<>();
        for (LocalAmountRow r : orders.localLineAmounts(orderNo, exclude)) {
            int idx = REFUNDED.equals(r.status) ? 0 : 1;
            lineAmounts
                            .computeIfAbsent(
                                    r.itemId, k -> new Money[] {
                                        Money.zero(SiteContext.currency()), Money.zero(SiteContext.currency())
                                    })[idx] =
                    Money.of(nz(r.amount), SiteContext.currency());
            lineQty.computeIfAbsent(r.itemId, k -> new Quantity[] {Quantity.ZERO, Quantity.ZERO})[idx] =
                    new Quantity(nz(r.quantity));
        }
        Map<Long, Map<String, Money>> splitSucceeded = new HashMap<>();
        Map<Long, Map<String, Money>> splitInFlight = new HashMap<>();
        for (LocalAmountRow r : orders.localSplitAmounts(orderNo, exclude)) {
            Map<Long, Map<String, Money>> target = REFUNDED.equals(r.status) ? splitSucceeded : splitInFlight;
            target.computeIfAbsent(r.itemId, k -> new HashMap<>())
                    .merge(
                            RefundMath.key(AmountComponent.valueOf(r.component), r.sourceId),
                            Money.of(nz(r.amount), SiteContext.currency()),
                            Money::plus);
        }
        Money orderSucceeded = Money.zero(SiteContext.currency());
        Money orderInFlight = Money.zero(SiteContext.currency());
        for (LocalAmountRow r : orders.localOrderAmounts(orderNo, exclude)) {
            if (REFUNDED.equals(r.status)) {
                orderSucceeded = Money.of(nz(r.amount), SiteContext.currency());
            } else {
                orderInFlight = Money.of(nz(r.amount), SiteContext.currency());
            }
        }
        return new LocalRefunds(lineAmounts, lineQty, splitSucceeded, splitInFlight, orderSucceeded, orderInFlight);
    }

    /** 逐行合并交易可退余额与本模块退款：已退金额 / 件数取两者较大者再加退款中，组件余额按 {@link RefundMath#effective}。 */
    private static Map<Long, LineFacts> lineFacts(RefundableView refundable, LocalRefunds local) {
        Map<Long, LineFacts> lines = new LinkedHashMap<>();
        for (LineBalance b : refundable.lines()) {
            Money[] la = local.lineAmounts().getOrDefault(b.itemId(), new Money[] {
                Money.zero(SiteContext.currency()), Money.zero(SiteContext.currency())
            });
            Quantity[] lq = local.lineQty().getOrDefault(b.itemId(), new Quantity[] {Quantity.ZERO, Quantity.ZERO});
            Money refunded = RefundMath.max(b.refundedAmount(), la[0]).plus(la[1]);
            Quantity tq = b.refundedQuantity() == null ? Quantity.ZERO : b.refundedQuantity();
            Quantity refundedQty = (tq.compareTo(lq[0]) >= 0 ? tq : lq[0]).plus(lq[1]);
            List<ComponentBalance> comps = RefundMath.effective(
                    b.components() == null ? List.of() : b.components(),
                    local.splitSucceeded().getOrDefault(b.itemId(), Map.of()),
                    local.splitInFlight().getOrDefault(b.itemId(), Map.of()));
            lines.put(
                    b.itemId(),
                    new LineFacts(
                            b.itemId(),
                            b.itemType(),
                            b.parentItemId(),
                            b.quantity(),
                            refundedQty,
                            b.payAmount(),
                            refunded,
                            comps));
        }
        return lines;
    }

    /** 第 4 层：支付单可退 = 实收 − 已退（退款中由支付自身预留，最终以支付校验为准）。查询失败时不预检。 */
    Money paymentRefundable(String parentOrderNo) {
        try {
            PaymentApi.PayOrderView p = payment.queryByParentOrder(parentOrderNo);
            if (p == null || p.paidAmount() == null) {
                return null;
            }
            Money refunded = p.refundedAmount() == null ? Money.zero(SiteContext.currency()) : p.refundedAmount();
            return p.paidAmount().minus(refunded);
        } catch (BizException e) {
            log.warn("payment refundable unavailable for {}: {}", parentOrderNo, e.code());
            return null;
        }
    }

    /** 售后政策快照（交易 order_item.after_sale_policy：returnDays、refundOnly、freeReturn、policyVersion）。 */
    PolicySnapshot policyOf(OrderContext ctx, ItemForAftersale it) {
        OrderForAftersaleView o = ctx.order();
        return policy(extensions, BizIdentityApi.forExtensions(o.bizCode(), o.sellerId(), o.fulfillmentType()), it);
    }

    /** 标准实现集（纯函数入口，单测用）。 */
    static PolicySnapshot policy(ItemForAftersale it) {
        return policy(STANDARD_EXTENSIONS, BizIdentityApi.forExtensions(null, 0L, null), it);
    }

    /** @param identity 子单的业务身份（订单快照上的 biz_code，平台 SPI 计划 A3b） */
    private static PolicySnapshot policy(ExtensionExecutor extensions, BizIdentity identity, ItemForAftersale it) {
        // 下游快照里标签与属性同表（LineAttrs.forStage）
        Map<String, String> snapshot = it.extAttrs() == null ? Map.of() : it.extAttrs();
        return extensions.reduce(
                AftersalePolicyExt.class,
                ExtFacts.forLine(identity, snapshot, snapshot, 0L, 0L, null),
                basePolicy(it),
                AftersalePolicyExt::apply);
    }

    private static PolicySnapshot basePolicy(ItemForAftersale it) {
        String json = it.afterSalePolicyJson();
        if (json == null || json.isBlank()) {
            return PolicySnapshot.DEFAULT;
        }
        JsonNode n = AftersaleSupport.JSON.readTree(json);
        return new PolicySnapshot(
                n.path("returnDays").asInt(0),
                n.path("refundOnly").asBoolean(false),
                n.path("freeReturn").asBoolean(false),
                n.hasNonNull("policyVersion") ? n.get("policyVersion").asString() : null,
                n.hasNonNull("qualityHours") ? n.get("qualityHours").asInt() : null);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
