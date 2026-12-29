package com.yuanyuan.trade.application.order;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.paytoken.PayableToken;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.trade.api.BuyerOrderApi;
import com.yuanyuan.trade.api.BuyerOrderTab;
import com.yuanyuan.trade.api.CloseReason;
import com.yuanyuan.trade.api.OperatorType;
import com.yuanyuan.trade.api.OrderActionCodes;
import com.yuanyuan.trade.api.OrderActionPolicy;
import com.yuanyuan.trade.api.OrderDetailView;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.api.Viewer;
import com.yuanyuan.trade.application.checkout.CheckoutPayments;
import com.yuanyuan.trade.domain.DefaultOrderActionPolicy;
import com.yuanyuan.trade.domain.PayStatus;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.OrderProgressMapper;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeOrderMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * 买家订单（交易“服务接口”BuyerOrderApi）：子单卡片列表、详情（含可执行操作）、待支付取消（先 tryClose，按父单关闭全部子单）、
 * 去支付前校验（签发 PayableToken，不延长 pay_deadline）。订单不属于该用户时 TRADE_ORDER_NOT_FOUND。取消前用 OrderActionPolicy.check 校验（展示与执行同一判定）。
 */
@Service
class BuyerOrderService implements BuyerOrderApi {

    private final TradeOrderMapper orderMapper;
    private final OrderLines orders;
    private final OrderViews views;
    private final OrderActionPolicy policy;
    private final OrderCloseService closer;
    private final CheckoutPayments checkout;
    private final OrderCancelService cancels;
    private final com.yuanyuan.trade.application.address.AddressChangeService addresses;
    private final RebuyReceiptService rebuyReceipts;
    private final OrderCompletionService completion;
    private final OrderProgressMapper progress;
    private final Clock clock;

    BuyerOrderService(
            TradeOrderMapper orderMapper,
            OrderLines orders,
            OrderViews views,
            OrderActionPolicy policy,
            OrderCloseService closer,
            CheckoutPayments checkout,
            OrderCancelService cancels,
            com.yuanyuan.trade.application.address.AddressChangeService addresses,
            RebuyReceiptService rebuyReceipts,
            OrderCompletionService completion,
            OrderProgressMapper progress,
            Clock clock) {
        this.orderMapper = orderMapper;
        this.orders = orders;
        this.views = views;
        this.policy = policy;
        this.closer = closer;
        this.checkout = checkout;
        this.cancels = cancels;
        this.addresses = addresses;
        this.rebuyReceipts = rebuyReceipts;
        this.completion = completion;
        this.progress = progress;
        this.clock = clock;
    }

    @Override
    public PageResult<OrderCardView> list(long userId, BuyerOrderTab tab, PageQuery page) {
        QueryWrapper<TradeOrderRow> q = visible(userId);
        BuyerOrderTab t = tab == null ? BuyerOrderTab.ALL : tab;
        switch (t) {
            case WAIT_PAY -> q.eq("status", OrderStatus.WAIT_PAY.name());
            case WAIT_SHIP -> q.eq("status", OrderStatus.WAIT_SHIP.name());
            case SHIPPED -> q.eq("status", OrderStatus.SHIPPED.name());
            case COMPLETED -> q.eq("status", OrderStatus.COMPLETED.name());
            case AFTERSALE -> aftersaleOnly(q);
            case ALL -> {}
        }
        return cards(q, page);
    }

    @Override
    public PageResult<OrderCardView> listIncludingDeleted(long userId, PageQuery page) {
        return cards(new QueryWrapper<TradeOrderRow>().eq("user_id", userId), page);
    }

    /** 买家自己能看到的子单：本人的、没有删除的（iteration-5 #1057）；列表与计数共用。 */
    private static QueryWrapper<TradeOrderRow> visible(long userId) {
        return new QueryWrapper<TradeOrderRow>().eq("user_id", userId).isNull("buyer_deleted_at");
    }

    private PageResult<OrderCardView> cards(QueryWrapper<TradeOrderRow> q, PageQuery page) {
        long total = orderMapper.selectCount(q);
        q.orderByDesc("created_at").orderByDesc("id").last("LIMIT " + page.size() + " OFFSET " + page.offset());
        List<TradeOrderRow> rows = orderMapper.selectList(q);
        Map<String, List<OrderItemRow>> items = orders
                .itemsOf(rows.stream().map(o -> o.orderNo).toList())
                .stream()
                .collect(Collectors.groupingBy(i -> i.orderNo));
        // 父单、兄弟子单与拒付一次批量查好，每张卡不再逐个查库（变更 iteration-5 #847）
        Map<String, ParentOrderRow> parents =
                orders.parents(rows.stream().map(o -> o.parentOrderNo).toList());
        OrderViews.Facts facts = views.prefetch(rows);
        List<OrderCardView> cards = rows.stream()
                .map(o -> {
                    ParentOrderRow parent = parents.get(o.parentOrderNo);
                    OrderStatus status = OrderStatus.valueOf(o.status);
                    return new OrderCardView(
                            o.orderNo,
                            o.parentOrderNo,
                            status,
                            OrderViews.buyerStatusText(o, facts),
                            views.lines(items.getOrDefault(o.orderNo, List.of()), facts),
                            Money.of(o.payAmount, SiteContext.currency()),
                            views.actions(o, parent, Viewer.BUYER, facts),
                            o.createdAt.toInstant(ZoneOffset.UTC),
                            o.bizCode,
                            OrderViews.subText(o, parent),
                            OrderViews.cancelRequested(o),
                            facts.siblings(o.parentOrderNo).size(),
                            OrderViews.parentPayAmount(parent));
                })
                .toList();
        return PageResult.of(cards, total, page);
    }

    /** 售后页签的条件：有售后或退款记录；列表与计数共用。 */
    private static QueryWrapper<TradeOrderRow> aftersaleOnly(QueryWrapper<TradeOrderRow> q) {
        return q.and(w -> w.ne("aftersale_status", "NONE").or().ne("refund_status", "NONE"));
    }

    @Override
    public OrderCounts counts(long userId) {
        Map<String, Long> byStatus = new HashMap<>();
        orderMapper
                .selectMaps(visible(userId).select("status", "COUNT(*) AS cnt").groupBy("status"))
                .forEach(m -> byStatus.put(String.valueOf(value(m, "status")), ((Number) value(m, "cnt")).longValue()));
        long aftersale = orderMapper.selectCount(aftersaleOnly(visible(userId)));
        return new OrderCounts(
                byStatus.getOrDefault(OrderStatus.WAIT_PAY.name(), 0L),
                byStatus.getOrDefault(OrderStatus.WAIT_SHIP.name(), 0L),
                byStatus.getOrDefault(OrderStatus.SHIPPED.name(), 0L),
                byStatus.getOrDefault(OrderStatus.COMPLETED.name(), 0L),
                aftersale,
                orderMapper.selectCount(aftersaleInProgress(visible(userId))));
    }

    /** 还在处理的售后与取消（与 {@link OrderViews#cancelRequested} 及动作判定的“处理中”同一口径，cn-#130）。 */
    private static QueryWrapper<TradeOrderRow> aftersaleInProgress(QueryWrapper<TradeOrderRow> q) {
        return q.and(w -> w.eq("aftersale_status", "IN_PROGRESS")
                .or(c -> c.isNotNull("cancel_request_no").eq("status", OrderStatus.WAIT_SHIP.name())));
    }

    /** 分组查询的列名大小写随驱动与别名设置不同，按不区分大小写取。 */
    private static Object value(Map<String, Object> row, String column) {
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey().equalsIgnoreCase(column)) {
                return e.getValue();
            }
        }
        return null;
    }

    @Override
    public OrderDetailView detail(long userId, String orderNo) {
        TradeOrderRow o = owned(userId, orderNo);
        return views.detail(o, orders.parent(o.parentOrderNo), Viewer.BUYER);
    }

    @Override
    public OrderDetailView detailIncludingDeleted(long userId, String orderNo) {
        TradeOrderRow o = ownedIncludingDeleted(userId, orderNo);
        return views.detail(o, orders.parent(o.parentOrderNo), Viewer.BUYER);
    }

    @Override
    public void requireOwned(long userId, String orderNo) {
        owned(userId, orderNo);
    }

    @Override
    public List<String> subOrderNos(long userId, String parentOrderNo) {
        ParentOrderRow p = orders.parent(parentOrderNo);
        if (p == null || p.userId == null || p.userId != userId) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
        return orders.ordersOf(parentOrderNo).stream()
                .filter(o -> o.buyerDeletedAt == null)
                .map(o -> o.orderNo)
                .sorted()
                .toList();
    }

    @Override
    public void cancel(long userId, String orderNo, String reason) {
        TradeOrderRow o = owned(userId, orderNo);
        if (OrderStatus.CLOSED.name().equals(o.status)) {
            return; // 幂等：已关闭直接返回
        }
        if (!OrderStatus.WAIT_PAY.name().equals(o.status)) {
            // 付款后：冷静期内一键取消 / 之后申请取消，交给售后拦截后退款（变更 iteration-3 #24）
            cancels.requestCancel(o, OperatorType.BUYER, userId, reason);
            return;
        }
        ParentOrderRow p = orders.parent(o.parentOrderNo);
        policy.check(
                OrderActionCodes.CANCEL,
                DefaultOrderActionPolicy.context(
                        o.fulfillmentType, OrderStatus.valueOf(o.status), p.payDeadline.toInstant(ZoneOffset.UTC)),
                Viewer.BUYER,
                clock.instant());
        closer.close(o.parentOrderNo, CloseReason.BUYER_CANCEL, OperatorType.BUYER, userId);
    }

    @Override
    public PayableView checkPayable(long userId, String parentOrderNo) {
        ParentOrderRow p = orders.parent(parentOrderNo);
        if (p == null || p.userId != userId) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
        Money amount = Money.of(p.totalPayAmount, SiteContext.currency());
        Instant deadline = p.payDeadline.toInstant(ZoneOffset.UTC);
        String reason = null;
        if (PayStatus.PAID.is(p.payStatus)) {
            reason = "PAID";
        } else if (PayStatus.CLOSED.is(p.payStatus)) {
            reason = "CLOSED";
        } else if (!clock.instant().isBefore(deadline)) {
            reason = "DEADLINE_PASSED";
        }
        PayableToken token = reason == null ? checkout.issue(parentOrderNo, userId, amount, deadline) : null;
        return new PayableView(parentOrderNo, userId, amount, deadline, reason == null, reason, p.bizType, token);
    }

    @Override
    public com.yuanyuan.trade.api.CheckoutApi.SubmitOrderView pay(PayCommand cmd) {
        PayableView v = checkPayable(cmd.userId(), cmd.parentOrderNo());
        if (!v.payable()) {
            throw "DEADLINE_PASSED".equals(v.notPayableReason())
                    ? new BizException(TradeError.TRADE_PAY_DEADLINE_PASSED)
                    : new BizException(TradeError.TRADE_STATUS_INVALID);
        }
        List<String> orderNos = orders.ordersOf(cmd.parentOrderNo()).stream()
                .map(o -> o.orderNo)
                .toList();
        String requestId = cmd.requestId() == null || cmd.requestId().isBlank()
                ? cmd.parentOrderNo() + ":repay:" + java.util.UUID.randomUUID()
                : cmd.parentOrderNo() + ":repay:" + cmd.requestId();
        return checkout.pay(new CheckoutPayments.PayRequest(
                cmd.parentOrderNo(),
                orderNos,
                v.amount(),
                v.payDeadline(),
                cmd.userId(),
                cmd.paymentMethod(),
                cmd.captchaToken(),
                requestId,
                cmd.clientIp(),
                cmd.sessionId(),
                cmd.deviceId()));
    }

    @Override
    public com.yuanyuan.trade.api.CheckoutApi.WalletOrderView createPayPalOrder(long userId, String parentOrderNo) {
        PayableView v = checkPayable(userId, parentOrderNo);
        if (!v.payable()) {
            throw "DEADLINE_PASSED".equals(v.notPayableReason())
                    ? new BizException(TradeError.TRADE_PAY_DEADLINE_PASSED)
                    : new BizException(TradeError.TRADE_STATUS_INVALID);
        }
        if (marketplace(userId, parentOrderNo)) {
            throw new BizException(com.yuanyuan.payment.api.PaymentError.PAY_CAPABILITY_UNSUPPORTED);
        }
        return checkout.walletOrder(parentOrderNo + ":repay:" + java.util.UUID.randomUUID(), userId, v.amount());
    }

    @Override
    public boolean marketplace(long userId, String parentOrderNo) {
        ParentOrderRow p = orders.parent(parentOrderNo);
        if (p == null || p.userId != userId) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
        return !checkout.sellerShares(parentOrderNo).isEmpty();
    }

    @Override
    public AddressChangePreview previewAddressChange(long userId, String parentOrderNo, long addressId) {
        return addresses.previewForBuyer(userId, parentOrderNo, addressId);
    }

    @Override
    public AddressChangeResult changeAddress(ChangeAddressCommand cmd) {
        return addresses.changeByBuyer(cmd);
    }

    @Override
    public RebuyView rebuy(long userId, String orderNo) {
        return rebuyReceipts.rebuy(userId, owned(userId, orderNo));
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public void confirmReceipt(long userId, String orderNo) {
        TradeOrderRow o = owned(userId, orderNo);
        if (OrderStatus.COMPLETED.name().equals(o.status)) {
            return;
        }
        policy.check(
                OrderActionCodes.CONFIRM_RECEIPT,
                views.context(o, orders.parent(o.parentOrderNo), false),
                Viewer.BUYER,
                clock.instant());
        if (!completion.completeByBuyer(o)) {
            throw new BizException(
                    TradeError.TRADE_ACTION_NOT_ALLOWED,
                    MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "receiptHeld"));
        }
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public DeletedOrderView delete(long userId, String orderNo) {
        return deleteOne(userId, ownedIncludingDeleted(userId, orderNo));
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public DeletedParentOrderView deleteByParent(long userId, String parentOrderNo) {
        ParentOrderRow p = orders.parent(parentOrderNo);
        if (p == null || p.userId == null || p.userId != userId) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
        List<String> deleted = new ArrayList<>();
        List<String> remaining = new ArrayList<>();
        BizException blocked = null;
        for (TradeOrderRow o : orders.ordersOf(parentOrderNo)) {
            try {
                deleteOne(userId, o);
                deleted.add(o.orderNo);
            } catch (BizException e) {
                remaining.add(o.orderNo);
                blocked = blocked == null ? e : blocked;
            }
        }
        if (deleted.isEmpty()) {
            throw blocked == null ? new BizException(TradeError.TRADE_ORDER_NOT_FOUND) : blocked;
        }
        return new DeletedParentOrderView(parentOrderNo, deleted, remaining);
    }

    /** 删除一个本人的子单；调用方已校验归属并开启事务。 */
    private DeletedOrderView deleteOne(long userId, TradeOrderRow o) {
        String orderNo = o.orderNo;
        if (o.buyerDeletedAt != null) {
            return deletedView(o);
        }
        policy.check(
                OrderActionCodes.DELETE,
                views.context(o, orders.parent(o.parentOrderNo), false),
                Viewer.BUYER,
                clock.instant());
        // 截到毫秒，与库里 DATETIME(3) 一致，重复删除返回同一时间
        LocalDateTime now =
                LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS);
        if (progress.markBuyerDeleted(orderNo, userId, now) == 0) {
            // 并发重复点击：另一请求已删除，按幂等返回；否则是状态刚变化（如新开了售后）
            TradeOrderRow latest = ownedIncludingDeleted(userId, orderNo);
            if (latest.buyerDeletedAt != null) {
                return deletedView(latest);
            }
            throw new BizException(TradeError.TRADE_ACTION_NOT_ALLOWED);
        }
        orders.log(orderNo, o.status, o.status, "BUYER_DELETE", OperatorType.BUYER.name(), userId, null, now);
        return new DeletedOrderView(orderNo, now.toInstant(ZoneOffset.UTC));
    }

    private static DeletedOrderView deletedView(TradeOrderRow o) {
        return new DeletedOrderView(o.orderNo, o.buyerDeletedAt.toInstant(ZoneOffset.UTC));
    }

    @Override
    public Set<String> deletedOrderNos(long userId, Collection<String> orderNos) {
        if (orderNos.isEmpty()) {
            return Set.of();
        }
        return orderMapper
                .selectList(new QueryWrapper<TradeOrderRow>()
                        .select("order_no")
                        .eq("user_id", userId)
                        .in("order_no", new LinkedHashSet<>(orderNos))
                        .isNotNull("buyer_deleted_at"))
                .stream()
                .map(o -> o.orderNo)
                .collect(Collectors.toSet());
    }

    @Override
    public ReceiptView receipt(long userId, String parentOrderNo) {
        return rebuyReceipts.receipt(userId, parentOrderNo);
    }

    /** 本人的、没有删除的子单；买家删除后与不存在同样处理。 */
    private TradeOrderRow owned(long userId, String orderNo) {
        TradeOrderRow o = ownedIncludingDeleted(userId, orderNo);
        if (o.buyerDeletedAt != null) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
        return o;
    }

    private TradeOrderRow ownedIncludingDeleted(long userId, String orderNo) {
        TradeOrderRow o = orders.order(orderNo);
        if (o == null || o.userId != userId) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
        return o;
    }
}
