package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.events.trade.OrderCancelRequested;
import com.yuanyuan.trade.api.CancelRequestReason;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.infrastructure.AftersaleLedgerMapper;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 付款后取消（交易“付款后取消（未出库）”、专题 10 §4 买家取消；迭代 3 切片 3）：子单待发货时，支付后冷静期（默认 30 分钟，sys_config
 * trade.cancel-cooling，与履约自动打单的冷静期保持一致）内为一键取消（BUYER_CANCEL_IN_COOLING），之后为申请取消（BUYER_CANCEL_REQUEST）；
 * 都发 OrderCancelRequested，由售后建系统“仅退款（未发货）”先拦截后退款，拦截成功全额退款后子单关闭，失败则告知签收后退货。
 * 子单置 aftersale_status = IN_PROGRESS 防重复提交（售后终态后由 {@link AftersaleOrderListener} 复位）。
 */
@Service
public class PaidOrderCancelService {

    static final String COOLING_KEY = "trade.cancel-cooling";
    static final Duration DEFAULT_COOLING = Duration.ofMinutes(30);

    private final OrderLines orders;
    private final AftersaleLedgerMapper ledger;
    private final ApplicationEventPublisher publisher;
    private final SysConfig config;
    private final Clock clock;

    PaidOrderCancelService(
            OrderLines orders,
            AftersaleLedgerMapper ledger,
            ApplicationEventPublisher publisher,
            SysConfig config,
            Clock clock) {
        this.orders = orders;
        this.ledger = ledger;
        this.publisher = publisher;
        this.config = config;
        this.clock = clock;
    }

    /** 冷静期截止（支付时间 + 冷静期）；未支付为空。 */
    public Instant coolingEndsAt(TradeOrderRow o) {
        return o.paidAt == null
                ? null
                : o.paidAt.toInstant(ZoneOffset.UTC).plus(config.getDuration(COOLING_KEY, DEFAULT_COOLING));
    }

    /**
     * 发起付款后取消；售后已在处理中时幂等返回（不重复发事件）。
     *
     * @param ops 客服代取消（OPS_CANCEL）
     */
    @Transactional
    public CancelRequestReason request(
            TradeOrderRow o, boolean ops, String operatorType, Long operatorId, String remark) {
        Instant now = clock.instant();
        LocalDateTime nowUtc = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        Instant cooling = coolingEndsAt(o);
        CancelRequestReason reason = ops
                ? CancelRequestReason.OPS_CANCEL
                : cooling != null && now.isBefore(cooling)
                        ? CancelRequestReason.BUYER_CANCEL_IN_COOLING
                        : CancelRequestReason.BUYER_CANCEL_REQUEST;
        if (ledger.markCancelRequested(o.orderNo, nowUtc) == 0) {
            TradeOrderRow cur = orders.requireOrder(o.orderNo);
            if ("WAIT_SHIP".equals(cur.status)) {
                return reason; // 已在取消 / 售后处理中
            }
            throw new BizException(TradeError.TRADE_CANCEL_NOT_ALLOWED);
        }
        List<OrderItemRow> items = orders.itemsOf(o.orderNo);
        String requestNo = "CR" + o.orderNo + "-" + o.version;
        publisher.publishEvent(new OrderCancelRequested(
                DomainEvent.newEventId(),
                o.orderNo,
                now,
                o.orderNo,
                o.parentOrderNo,
                o.userId,
                o.sellerId,
                items.stream().map(i -> i.itemId).toList(),
                reason.name(),
                requestNo));
        orders.log(
                o.orderNo,
                o.status,
                o.status,
                "CANCEL_REQUESTED",
                operatorType,
                operatorId,
                reason.name() + (remark == null ? "" : ": " + remark),
                nowUtc);
        return reason;
    }
}
