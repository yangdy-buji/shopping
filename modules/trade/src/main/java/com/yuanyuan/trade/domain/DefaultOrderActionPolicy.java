package com.yuanyuan.trade.domain;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.FulfillmentType;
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
import java.util.function.IntSupplier;

/**
 * 可执行操作的唯一判定（专题“交易状态机与钱货一致性”§4、§5）：当前阶段白名单 + 订单事实。展示（{@link #compute}）与执行（{@link #check}）共用。
 *
 * <ul>
 *   <li>迭代 2：PAY、CANCEL（待支付）与 VIEW_LOGISTICS（无包裹时不可用）
 *   <li>迭代 3：买家 CANCEL_AFTER_PAY（已付款未出库；冷静期内外的语义差别由取消服务按付款时间决定）、MODIFY_ADDRESS（实物、全部子单未出库、次数未满）；
 *       运营 FORCE_CLOSE（仅待支付）、CANCEL_BY_OPS（同买家申请取消）、MODIFY_ADDRESS、COMPLETE_BY_OPS（已发货且无暂停）、POSTPONE_COMPLETION（已发货）。
 *       拒付暂停（disputeHold）时取消与改地址不可用；已有进行中的取消请求或售后时不能再取消或改地址
 * </ul>
 *
 * 改地址是父单维度：调用方构造 MODIFY_ADDRESS 的上下文时 packageOutbound 取“父单下任一实物子单已出库”。
 *
 * <p>判定分两层：先看 {@link BuiltinFlow#stageActions} 的阶段白名单（不在白名单 → 不可用），再按动作检查订单事实。
 * 判定是纯函数、无副作用；执行侧（取消、改地址、运营操作）在事务内先 {@link #check} 再做条件更新（WHERE 当前状态 + version），
 * 所以展示时可用、执行时状态已变的竞态由条件更新兜底（影响 0 行即冲突），本类不负责并发控制。
 * 规则依据：“钱货互锁，先锁后动”——已出库（packageOutbound）后不能一键取消或改地址，只能走售后退货（专题 10 §2、§4、§8）。
 */
public final class DefaultOrderActionPolicy implements OrderActionPolicy, OrderActionCalculator {

    static final MessageText NOT_AVAILABLE = MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "notAvailable");

    private final IntSupplier maxAddressChanges;

    public DefaultOrderActionPolicy() {
        this(() -> 2);
    }

    /** @param maxAddressChanges 每个父单最多改地址次数（sys_config trade.address-change.max） */
    public DefaultOrderActionPolicy(IntSupplier maxAddressChanges) {
        this.maxAddressChanges = maxAddressChanges;
    }

    /** 单个动作的可用性与不可用原因；不在当前阶段白名单内的动作一律不可用。 */
    @Override
    public ActionView evaluate(String actionCode, OrderActionContext ctx, Viewer viewer, Instant now) {
        Set<String> allowed =
                ctx.stageActions() == null ? Set.of() : ctx.stageActions().getOrDefault(viewer, Set.of());
        if (!allowed.contains(actionCode)) {
            return disabled(actionCode, NOT_AVAILABLE);
        }
        return switch (actionCode) {
            case OrderActionCodes.PAY ->
                payOrCancel(
                        actionCode,
                        ctx,
                        now,
                        MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "payWindowClosed"));
            // 取消与强制关单不受付款时限限制：过了截止时间仍可主动关单（与超时关单任务以条件更新竞争，只会关一次）
            case OrderActionCodes.CANCEL, OrderActionCodes.FORCE_CLOSE -> payOrCancel(actionCode, ctx, now, null);
            case OrderActionCodes.VIEW_LOGISTICS ->
                ctx.packageOutbound()
                        ? new ActionView(actionCode, true, null, null)
                        : disabled(
                                actionCode,
                                MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "trackingUnavailable"));
            // 查看券 / 凭证（虚拟子单，迭代 5 切片 5A）：阶段白名单内即可用，内容与可用性由履约按券 / 凭证判定
            case OrderActionCodes.VIEW_CODE -> new ActionView(actionCode, true, null, null);
            case OrderActionCodes.CANCEL_AFTER_PAY -> {
                ActionView base = cancelAfterPay(actionCode, ctx);
                yield base.enabled() && ctx.pickupCancelLock() != null
                        ? disabled(actionCode, pickupLockReason(ctx.pickupCancelLock()))
                        : base;
            }
            case OrderActionCodes.CANCEL_BY_OPS -> cancelAfterPay(actionCode, ctx);
            case OrderActionCodes.MODIFY_ADDRESS -> modifyAddress(ctx);
            // 再次购买：把仍在售的商品按当前价加入购物车（不可售的由执行侧逐行跳过并提示），阶段白名单内即可用
            case OrderActionCodes.REBUY -> new ActionView(actionCode, true, null, null);
            // 收据：付款后才有（已关闭的订单若曾付款，收据含退款记录）
            case OrderActionCodes.DOWNLOAD_RECEIPT ->
                ctx.hasReceipt()
                        ? new ActionView(actionCode, true, null, null)
                        : disabled(
                                actionCode,
                                MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "receiptUnavailable"));
            case OrderActionCodes.COMPLETE_BY_OPS -> {
                if (ctx.status() != OrderStatus.SHIPPED) {
                    yield disabled(
                            actionCode,
                            MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "completeShippedOnly"));
                }
                yield ctx.autoCompleteHeld()
                        ? disabled(
                                actionCode, MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "completionHeld"))
                        : new ActionView(actionCode, true, null, null);
            }
            // 买家确认收货（中国站，C4-1a，cn-#40）：已发货且没有暂停原因（进行中的售后、拒付、物流异常）；与运营代为完成同一条件
            case OrderActionCodes.CONFIRM_RECEIPT -> {
                if (ctx.status() != OrderStatus.SHIPPED) {
                    yield disabled(
                            actionCode, MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "receiptShippedOnly"));
                }
                yield ctx.autoCompleteHeld()
                        ? disabled(actionCode, MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "receiptHeld"))
                        : new ActionView(actionCode, true, null, ctx.autoCompleteAt());
            }
            case OrderActionCodes.DELETE -> delete(ctx);
            case OrderActionCodes.POSTPONE_COMPLETION ->
                ctx.status() == OrderStatus.SHIPPED
                        ? new ActionView(actionCode, true, null, ctx.autoCompleteAt())
                        : disabled(
                                actionCode,
                                MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "postponeShippedOnly"));
            default -> disabled(actionCode, NOT_AVAILABLE);
        };
    }

    /**
     * 付款后取消（买家一键取消 / 申请取消、客服取消）：只在待发货、未出库、无拒付、无进行中取消或售后时可用。
     * 冷静期内外的差别（免审一键取消 vs 申请取消）不在这里判定，由 OrderCancelService 按付款时间决定（06-交易“付款后取消”）。
     */
    private static ActionView cancelAfterPay(String code, OrderActionContext ctx) {
        if (ctx.status() != OrderStatus.WAIT_SHIP) {
            return disabled(code, MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "cannotCancel"));
        }
        if (ctx.disputeHold()) {
            return disabled(code, MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "disputeHold"));
        }
        if (ctx.packageOutbound()) {
            return disabled(
                    code, MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "shippedReturnAfterDelivery"));
        }
        if (ctx.hasOpenAftersale()) {
            return disabled(code, MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "requestInProgress"));
        }
        return new ActionView(code, true, null, null);
    }

    /** 自提单只限买家自己取消（cn-#148）：截单后门店已订货，逾期未取不退款；客服仍可代为取消。 */
    private static MessageText pickupLockReason(String lock) {
        return MessageText.variant(
                TradeError.TRADE_ACTION_NOT_ALLOWED,
                com.yuanyuan.fulfillment.api.PickupApi.LOCK_OVERDUE.equals(lock) ? "pickupOverdue" : "pickupCutoff");
    }

    /** 买家删除订单（iteration-5 #1057）：已完成或已取消，且没有处理中的售后、退款与拒付。 */
    private static ActionView delete(OrderActionContext ctx) {
        String code = OrderActionCodes.DELETE;
        if (ctx.status() != OrderStatus.COMPLETED && ctx.status() != OrderStatus.CLOSED) {
            return disabled(code, NOT_AVAILABLE);
        }
        if (ctx.disputeHold()) {
            return disabled(code, MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "disputeHold"));
        }
        if (ctx.hasOpenAftersale()) {
            return disabled(code, MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "deleteAftersaleOpen"));
        }
        return new ActionView(code, true, null, null);
    }

    /** 付款后改地址（专题 10 §8.1）：实物、待发货、父单下全部实物子单未出库、无拒付与进行中售后、次数未达上限。 */
    private ActionView modifyAddress(OrderActionContext ctx) {
        String code = OrderActionCodes.MODIFY_ADDRESS;
        if (ctx.status() != OrderStatus.WAIT_SHIP || ctx.fulfillmentType() != FulfillmentType.PHYSICAL) {
            return disabled(code, MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "addressNotChangeable"));
        }
        if (ctx.disputeHold()) {
            return disabled(code, MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "disputeHold"));
        }
        if (ctx.packageOutbound()) {
            return disabled(code, MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "packageShipped"));
        }
        if (ctx.hasOpenAftersale()) {
            return disabled(code, MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "requestInProgress"));
        }
        int max = maxAddressChanges.getAsInt();
        if (ctx.addressChangeCount() >= max) {
            return disabled(code, addressLimitReason(max));
        }
        return new ActionView(code, true, null, null);
    }

    /**
     * 次数上限文案随 sys_config trade.address-change.max 变化（默认 2 次时与 TRADE_ADDRESS_CHANGE_LIMIT 默认文案一致）：
     * 1 次 once、2 次 twice、其余 “{n} times”，分别是 TRADE_ADDRESS_CHANGE_LIMIT 的 .once / 默认 / .times。
     */
    public static MessageText addressLimitReason(int max) {
        return switch (max) {
            case 1 -> MessageText.variant(TradeError.TRADE_ADDRESS_CHANGE_LIMIT, "once");
            case 2 -> MessageText.of(TradeError.TRADE_ADDRESS_CHANGE_LIMIT);
            default -> MessageText.variant(TradeError.TRADE_ADDRESS_CHANGE_LIMIT, "times", String.valueOf(max));
        };
    }

    /**
     * 待支付阶段的动作。{@code expiredReason} 非空时（PAY）过了 payDeadline 不可用——这就是“发起支付时校验 pay_deadline”的读时判定，
     * 与每分钟扫表关单共同保证超时订单不再被支付（专题 08-超时与定时任务）。
     */
    private static ActionView payOrCancel(String code, OrderActionContext ctx, Instant now, MessageText expiredReason) {
        if (ctx.status() != OrderStatus.WAIT_PAY) {
            return disabled(code, MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "orderLocked"));
        }
        if (expiredReason != null && ctx.payDeadline() != null && !now.isBefore(ctx.payDeadline())) {
            return ActionView.disabled(code, expiredReason, ctx.payDeadline());
        }
        return new ActionView(code, true, null, ctx.payDeadline());
    }

    private static ActionView disabled(String code, MessageText reason) {
        return ActionView.disabled(code, reason, null);
    }

    /** 执行前校验：与展示同一判定，不可用抛 TRADE_ACTION_NOT_ALLOWED（带不可用原因）。 */
    @Override
    public void check(String actionCode, OrderActionContext ctx, Viewer viewer, Instant now) {
        ActionView v = evaluate(actionCode, ctx, viewer, now);
        if (!v.enabled()) {
            // 与展示同一文案 key（提示文案 I18N 第二阶段 · 交易，iteration-4 #290）
            throw v.reasonText() != null
                    ? new BizException(TradeError.TRADE_ACTION_NOT_ALLOWED, v.reasonText())
                    : new BizException(TradeError.TRADE_ACTION_NOT_ALLOWED);
        }
    }

    /** 展示用：列出当前阶段白名单内的全部动作及其可用性（按动作码排序，输出稳定）。 */
    @Override
    public List<ActionView> compute(OrderActionContext ctx, Viewer viewer, Instant now) {
        Map<Viewer, Set<String>> stage = ctx.stageActions() == null ? Map.of() : ctx.stageActions();
        List<ActionView> out = new ArrayList<>();
        for (String code : new TreeSet<>(stage.getOrDefault(viewer, Set.of()))) {
            out.add(evaluate(code, ctx, viewer, now));
        }
        // 挂在服务行上的动作：可否预约、改约由履约判定（WorkOrderRules），这里只转述，不重复 24 小时规则
        if (viewer == Viewer.BUYER && ctx.services() != null) {
            for (ServiceActionHint h : ctx.services()) {
                out.add(new ActionView(OrderActionCodes.VIEW_SERVICE + ":" + h.itemId(), true, null, null));
                if (h.bookable()) {
                    out.add(new ActionView(OrderActionCodes.BOOK_SERVICE + ":" + h.itemId(), true, null, null));
                }
                if (h.reschedulable()) {
                    out.add(new ActionView(OrderActionCodes.RESCHEDULE_SERVICE + ":" + h.itemId(), true, null, null));
                }
            }
        }
        return out;
    }

    /** 只有状态与付款时限的上下文（迭代 2 口径，测试与待支付场景用）。 */
    public static OrderActionContext context(FulfillmentType fulfillmentType, OrderStatus status, Instant payDeadline) {
        return context(new OrderFacts(fulfillmentType, status, payDeadline, 0, 1, false, null, false, false));
    }

    /**
     * 订单事实（迭代 3）。
     *
     * @param packageOutbound 本子单（或改地址时父单下任一实物子单）已有包裹出库
     * @param hasOpenAftersale 已有付款后取消请求或进行中的售后
     * @param disputeHold 子单处于拒付中（trade_order_dispute 有 OPEN 记录，迭代 4）
     * @param hasReceipt 已付款（收据按订单快照即时生成，iteration-4 #335）
     */
    public record OrderFacts(
            FulfillmentType fulfillmentType,
            OrderStatus status,
            Instant payDeadline,
            int addressChangeCount,
            int addressVersion,
            boolean packageOutbound,
            Instant autoCompleteAt,
            boolean autoCompleteHeld,
            boolean hasOpenAftersale,
            boolean disputeHold,
            boolean hasReceipt) {

        /** 迭代 4 口径（无收据事实）。 */
        public OrderFacts(
                FulfillmentType fulfillmentType,
                OrderStatus status,
                Instant payDeadline,
                int addressChangeCount,
                int addressVersion,
                boolean packageOutbound,
                Instant autoCompleteAt,
                boolean autoCompleteHeld,
                boolean hasOpenAftersale,
                boolean disputeHold) {
            this(
                    fulfillmentType,
                    status,
                    payDeadline,
                    addressChangeCount,
                    addressVersion,
                    packageOutbound,
                    autoCompleteAt,
                    autoCompleteHeld,
                    hasOpenAftersale,
                    disputeHold,
                    false);
        }

        /** 迭代 3 口径（无拒付事实）。 */
        public OrderFacts(
                FulfillmentType fulfillmentType,
                OrderStatus status,
                Instant payDeadline,
                int addressChangeCount,
                int addressVersion,
                boolean packageOutbound,
                Instant autoCompleteAt,
                boolean autoCompleteHeld,
                boolean hasOpenAftersale) {
            this(
                    fulfillmentType,
                    status,
                    payDeadline,
                    addressChangeCount,
                    addressVersion,
                    packageOutbound,
                    autoCompleteAt,
                    autoCompleteHeld,
                    hasOpenAftersale,
                    false,
                    false);
        }
    }

    public static OrderActionContext context(OrderFacts f) {
        return context(f, List.of());
    }

    /** @param services 服务行的工单提示（迭代 6 切片 6A） */
    public static OrderActionContext context(OrderFacts f, List<ServiceActionHint> services) {
        return context(f, services, false);
    }

    /** @param pickup 门店自提（cn-#144）：没有收货地址、物流与确认收货 */
    public static OrderActionContext context(OrderFacts f, List<ServiceActionHint> services, boolean pickup) {
        return context(f, services, pickup, null, false);
    }

    public static OrderActionContext context(
            OrderFacts f, List<ServiceActionHint> services, boolean pickup, String pickupCancelLock) {
        return context(f, services, pickup, pickupCancelLock, false);
    }

    /**
     * @param pickupCancelLock 见 {@link com.yuanyuan.fulfillment.api.PickupApi.OrderPickup#cancelLock()}
     * @param instant 同城即时配送（cn-#170）：不能改地址
     */
    public static OrderActionContext context(
            OrderFacts f, List<ServiceActionHint> services, boolean pickup, String pickupCancelLock, boolean instant) {
        return new OrderActionContext(
                f.status(),
                BuiltinFlow.FLOW_CODE,
                BuiltinFlow.stageOf(f.status()),
                pickup
                        ? BuiltinFlow.pickupActions(f.status())
                        : instant
                                ? BuiltinFlow.instantActions(f.status())
                                : BuiltinFlow.stageActions(f.status(), f.fulfillmentType()),
                f.fulfillmentType(),
                f.addressChangeCount(),
                f.addressVersion(),
                f.disputeHold(),
                f.packageOutbound(),
                f.payDeadline(),
                f.autoCompleteAt(),
                f.autoCompleteHeld(),
                null,
                f.hasOpenAftersale(),
                f.hasReceipt(),
                services,
                pickupCancelLock);
    }
}
