package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.log.BizLogContext;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.payment.api.CloseOutcome;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.trade.api.CloseReason;
import com.yuanyuan.trade.api.OperatorType;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.OrderTrigger;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.application.limit.PurchaseLimitService;
import com.yuanyuan.trade.application.limit.UnpaidQuota;
import com.yuanyuan.trade.domain.PayStatus;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeJson;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import com.yuanyuan.trade.infrastructure.TradeSqlMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;

/**
 * 待支付关单（交易“待支付取消 / 超时关单”；系统交互 §4.6；专题“废单与资源补偿”§9）：先在事务外同步调支付 tryClose（可能经渠道查询并取消处理中的尝试，
 * 不持有行锁）。CLOSABLE → 本地事务内父单条件更新 UNPAID → CLOSED（与支付成功互斥）、子单条件更新 WAIT_PAY → CLOSED、库存 unlock、回退限购计数与购买记录、
 * 回减待付款配额，发各子单 OrderClosed（营销据此释放券与名额）。PAYING → close_retry_at = 当前 + 5 分钟（pay_deadline 不变），最多顺延 2 次，之后转人工告警。
 */
@Service
public class OrderCloseService {

    private static final Logger log = LoggerFactory.getLogger(OrderCloseService.class);
    static final Duration RETRY_DELAY = Duration.ofMinutes(5);
    static final int MAX_RETRIES = 2;

    /** 关单结果。 */
    public enum Result {
        CLOSED,
        ALREADY_DONE,
        NOT_DUE,
        POSTPONED,
        MANUAL
    }

    private final OrderLines orders;
    private final TradeSqlMapper sql;
    private final PaymentApi payment;
    private final StockApi stock;
    private final ServiceAppointmentApi appointments;
    private final PurchaseLimitService limits;
    private final UnpaidQuota unpaid;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final OrderBizCodeService bizCodes;

    OrderCloseService(
            OrderLines orders,
            TradeSqlMapper sql,
            PaymentApi payment,
            StockApi stock,
            ServiceAppointmentApi appointments,
            PurchaseLimitService limits,
            UnpaidQuota unpaid,
            ApplicationEventPublisher events,
            TransactionTemplate tx,
            Clock clock,
            OrderBizCodeService bizCodes) {
        this.bizCodes = bizCodes;
        this.orders = orders;
        this.sql = sql;
        this.payment = payment;
        this.stock = stock;
        this.appointments = appointments;
        this.limits = limits;
        this.unpaid = unpaid;
        this.events = events;
        this.tx = tx;
        this.clock = clock;
    }

    /**
     * 关闭父单下全部待支付子单。PAY_TIMEOUT 时读时判定 pay_deadline 已过（扫描与读时判定共同保证）；买家取消遇 PAYING 抛 TRADE_PAYMENT_IN_PROGRESS。
     */
    public Result close(String parentOrderNo, CloseReason reason, OperatorType operatorType, Long operatorId) {
        return close(parentOrderNo, reason, operatorType, operatorId, null);
    }

    /** @param inTx 关单成功时在同一本地事务内执行（运营关单的审计） */
    public Result close(
            String parentOrderNo, CloseReason reason, OperatorType operatorType, Long operatorId, Runnable inTx) {
        ParentOrderRow p = orders.parent(parentOrderNo);
        if (p == null) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
        if (!PayStatus.UNPAID.is(p.payStatus)) {
            return Result.ALREADY_DONE;
        }
        Instant now = clock.instant();
        if (reason == CloseReason.PAY_TIMEOUT
                && p.payDeadline.toInstant(ZoneOffset.UTC).isAfter(now)) {
            return Result.NOT_DUE;
        }
        // 从未发起支付时支付侧落墓碑支付单，带父单业务身份（平台 SPI A4，platform-spi #18）；关单期间日志带业务身份（A7，#62）
        String bizCode = bizCodes.parentBizCode(parentOrderNo);
        try (BizLogContext.Scope ignored = BizLogContext.open(bizCode)) {
            return closeDue(p, parentOrderNo, reason, operatorType, operatorId, inTx, now, bizCode);
        }
    }

    private Result closeDue(
            ParentOrderRow p,
            String parentOrderNo,
            CloseReason reason,
            OperatorType operatorType,
            Long operatorId,
            Runnable inTx,
            Instant now,
            String bizCode) {
        CloseOutcome outcome = payment.tryClose(parentOrderNo, reason.name(), bizCode);
        if (outcome == CloseOutcome.PAYING) {
            if (reason == CloseReason.BUYER_CANCEL || reason == CloseReason.OPS_CLOSE) {
                throw new BizException(TradeError.TRADE_PAYMENT_IN_PROGRESS);
            }
            if (p.closeRetryCount != null && p.closeRetryCount >= MAX_RETRIES) {
                log.error(
                        "close postponed {} times and payment still in progress, manual handling required: parent={}",
                        MAX_RETRIES,
                        parentOrderNo);
                sql.postponeClose(
                        parentOrderNo,
                        LocalDateTime.ofInstant(now.plus(Duration.ofHours(1)), ZoneOffset.UTC),
                        LocalDateTime.ofInstant(now, ZoneOffset.UTC));
                return Result.MANUAL;
            }
            sql.postponeClose(
                    parentOrderNo,
                    LocalDateTime.ofInstant(now.plus(RETRY_DELAY), ZoneOffset.UTC),
                    LocalDateTime.ofInstant(now, ZoneOffset.UTC));
            return Result.POSTPONED;
        }
        Boolean closed = tx.execute(s -> {
            boolean done = closeLocally(p, reason, operatorType, operatorId);
            if (done && inTx != null) {
                inTx.run();
            }
            return done;
        });
        return Boolean.TRUE.equals(closed) ? Result.CLOSED : Result.ALREADY_DONE;
    }

    private boolean closeLocally(ParentOrderRow p, CloseReason reason, OperatorType operatorType, Long operatorId) {
        Instant at = clock.instant();
        LocalDateTime now = LocalDateTime.ofInstant(at, ZoneOffset.UTC);
        if (sql.markParentClosed(p.parentOrderNo, now) == 0) {
            return false; // 已支付或已关闭（与支付成功竞态时以先到者为准）
        }
        List<TradeOrderRow> subs = orders.ordersOf(p.parentOrderNo);
        for (TradeOrderRow o : subs) {
            if (!OrderStatus.WAIT_PAY.name().equals(o.status)) {
                continue;
            }
            if (sql.closeUnpaidOrder(o.orderNo, o.version, reason.name(), now) == 0) {
                throw new IllegalStateException("order changed concurrently: " + o.orderNo);
            }
            orders.log(
                    o.orderNo,
                    OrderStatus.WAIT_PAY.name(),
                    OrderStatus.CLOSED.name(),
                    trigger(reason).name(),
                    operatorType.name(),
                    operatorId,
                    null,
                    now);
            limits.release(p.parentOrderNo, o.orderNo);
        }
        // 释放按预占的相反顺序：时段 → 库存（06-交易“待支付取消 / 超时关单”）
        appointments.releaseByOrder(p.parentOrderNo);
        stock.unlock(new StockApi.UnlockCommand(p.parentOrderNo, List.of(), reason.name()));
        Map<String, String> identity = TradeJson.read(p.riskIdentity, new TypeReference<Map<String, String>>() {});
        unpaid.release(
                p.userId,
                identity == null ? null : identity.get("addressHash"),
                identity == null ? null : identity.get("deviceHash"));
        for (TradeOrderRow o : subs) {
            events.publishEvent(new OrderClosed(
                    UUID.randomUUID().toString(),
                    o.orderNo,
                    at,
                    p.parentOrderNo,
                    p.userId,
                    o.sellerId,
                    reason.name(),
                    false,
                    OrderEvents.lines(orders.itemsOf(o.orderNo)),
                    o.bizCode));
        }
        return true;
    }

    /** 关单原因 → 订单日志事件：买家取消、超时，其余（运营强制关单等）记 OPS_CLOSE。 */
    static OrderTrigger trigger(CloseReason reason) {
        return switch (reason) {
            case BUYER_CANCEL -> OrderTrigger.BUYER_CANCEL;
            case PAY_TIMEOUT -> OrderTrigger.PAY_TIMEOUT;
            default -> OrderTrigger.OPS_CLOSE;
        };
    }
}
