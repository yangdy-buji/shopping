package com.yuanyuan.trade.domain;

import com.yuanyuan.common.BizException;
import com.yuanyuan.trade.api.ActionView;
import com.yuanyuan.trade.api.OrderActionCalculator;
import com.yuanyuan.trade.api.OrderActionCodes;
import com.yuanyuan.trade.api.OrderActionPolicy;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.api.Viewer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 可执行操作的唯一判定（专题“交易状态机与钱货一致性”§4、§5）：当前阶段白名单 + 订单事实。展示（{@link #compute}）与执行（{@link #check}）共用。
 * 迭代 2 判定 PAY、CANCEL（待支付）与 VIEW_LOGISTICS（无包裹时不可用）；其余动作不在白名单中，一律不可用。
 */
public final class DefaultOrderActionPolicy implements OrderActionPolicy, OrderActionCalculator {

    @Override
    public ActionView evaluate(String actionCode, OrderActionContext ctx, Viewer viewer, Instant now) {
        Set<String> allowed =
                ctx.stageActions() == null ? Set.of() : ctx.stageActions().getOrDefault(viewer, Set.of());
        if (!allowed.contains(actionCode)) {
            return new ActionView(actionCode, false, "This action isn't available for this order.", null);
        }
        return switch (actionCode) {
            case OrderActionCodes.PAY ->
                payOrCancel(actionCode, ctx, now, "The payment window for this order has closed.");
            case OrderActionCodes.CANCEL -> payOrCancel(actionCode, ctx, now, null);
            case OrderActionCodes.CANCEL_AFTER_PAY -> cancelAfterPay(ctx);
            case OrderActionCodes.VIEW_LOGISTICS ->
                ctx.packageOutbound()
                        ? new ActionView(actionCode, true, null, null)
                        : new ActionView(actionCode, false, "Tracking isn't available yet.", null);
            default -> new ActionView(actionCode, false, "This action isn't available for this order.", null);
        };
    }

    private static ActionView payOrCancel(String code, OrderActionContext ctx, Instant now, String expiredReason) {
        if (ctx.status() != OrderStatus.WAIT_PAY) {
            return new ActionView(code, false, "This order can no longer be changed.", null);
        }
        if (expiredReason != null && ctx.payDeadline() != null && !now.isBefore(ctx.payDeadline())) {
            return new ActionView(code, false, expiredReason, ctx.payDeadline());
        }
        return new ActionView(code, true, null, ctx.payDeadline());
    }

    /**
     * 付款后取消（迭代 3 切片 3）：待发货、无进行中的售后、无拒付、无包裹出库时可用；deadline 为冷静期截止（之前为一键取消，之后为申请取消）。
     * 已出库与否最终以履约拦截结果为准（拦截失败告知签收后退货）。
     */
    private static ActionView cancelAfterPay(OrderActionContext ctx) {
        String code = OrderActionCodes.CANCEL_AFTER_PAY;
        if (ctx.status() != OrderStatus.WAIT_SHIP || ctx.packageOutbound()) {
            return new ActionView(code, false, "This order has shipped. You can return it after delivery.", null);
        }
        if (ctx.disputeHold()) {
            return new ActionView(code, false, "This order is under a payment dispute.", null);
        }
        if (ctx.hasOpenAftersale()) {
            return new ActionView(code, false, "A cancellation or refund request is already in progress.", null);
        }
        return new ActionView(code, true, null, ctx.payDeadline());
    }

    @Override
    public void check(String actionCode, OrderActionContext ctx, Viewer viewer, Instant now) {
        ActionView v = evaluate(actionCode, ctx, viewer, now);
        if (!v.enabled()) {
            throw new BizException(TradeError.TRADE_ACTION_NOT_ALLOWED, v.reason());
        }
    }

    @Override
    public List<ActionView> compute(OrderActionContext ctx, Viewer viewer, Instant now) {
        Map<Viewer, Set<String>> stage = ctx.stageActions() == null ? Map.of() : ctx.stageActions();
        List<ActionView> out = new ArrayList<>();
        for (String code : new TreeSet<>(stage.getOrDefault(viewer, Set.of()))) {
            out.add(evaluate(code, ctx, viewer, now));
        }
        return out;
    }

    /**
     * 待发货子单的订单事实（迭代 3 切片 3）：coolingEndsAt 放在 payDeadline 位（待发货时付款时限已无意义，表示付款后冷静期截止），
     * hasOpenAftersale 取 trade_order.aftersale_status。
     */
    public static OrderActionContext paidContext(
            String fulfillmentType,
            OrderStatus status,
            Instant payDeadline,
            Instant coolingEndsAt,
            boolean hasOpenAftersale) {
        OrderActionContext c =
                context(fulfillmentType, status, status == OrderStatus.WAIT_PAY ? payDeadline : coolingEndsAt);
        return new OrderActionContext(
                c.status(),
                c.flowCode(),
                c.stage(),
                c.stageActions(),
                c.fulfillmentType(),
                c.addressChangeCount(),
                c.addressVersion(),
                c.disputeHold(),
                c.packageOutbound(),
                c.payDeadline(),
                c.autoCompleteAt(),
                c.autoCompleteHeld(),
                c.aftersaleDeadline(),
                hasOpenAftersale,
                c.hasReceipt(),
                c.services());
    }

    /** 迭代 2 的订单事实：内置流程、无包裹、无售后。 */
    public static OrderActionContext context(String fulfillmentType, OrderStatus status, Instant payDeadline) {
        return new OrderActionContext(
                status,
                BuiltinFlow.FLOW_CODE,
                BuiltinFlow.stageOf(status),
                BuiltinFlow.stageActions(status),
                fulfillmentType,
                0,
                1,
                false,
                false,
                payDeadline,
                null,
                false,
                null,
                false,
                false,
                List.of());
    }
}
