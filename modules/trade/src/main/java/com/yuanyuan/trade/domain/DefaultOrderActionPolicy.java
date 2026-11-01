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
