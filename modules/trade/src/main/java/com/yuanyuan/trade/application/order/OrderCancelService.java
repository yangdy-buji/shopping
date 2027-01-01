package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.log.BizLogContext;
import com.yuanyuan.events.trade.OrderCancelRequested;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.trade.api.CancelRequestReason;
import com.yuanyuan.trade.api.OperatorType;
import com.yuanyuan.trade.api.OrderActionCodes;
import com.yuanyuan.trade.api.OrderActionPolicy;
import com.yuanyuan.trade.api.OrderTrigger;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.api.Viewer;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.OrderProgressMapper;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import com.yuanyuan.user.api.AuditApi;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 付款后取消（交易“付款后取消（未出库）”；专题“交易状态机与钱货一致性”§4；变更 iteration-3 #24）：交易只校验并发起请求，退款与拦截由售后处理。
 * <ul>
 *   <li>判定：OrderActionPolicy（买家 CANCEL_AFTER_PAY、运营 CANCEL_BY_OPS），与订单详情按钮同一判定
 *   <li>原因：运营 → OPS_CANCEL；买家付款后冷静期（sys_config trade.cancel.cooling-period，默认 30 分钟）内 → BUYER_CANCEL_IN_COOLING（售后免审拦截后即退），
 *       之后 → BUYER_CANCEL_REQUEST（拦截成功才退，失败转退货并告知）
 *   <li>本地事务：条件更新 cancel_request_no（WAIT_SHIP、未出库、尚无请求）→ 订单日志 → 发 OrderCancelRequested（整张子单的行）；运营另记审计（同一事务）。
 *       幂等：已有取消请求直接返回
 * </ul>
 */
@Service
class OrderCancelService {

    private final OrderLines orders;
    private final OrderViews views;
    private final OrderActionPolicy policy;
    private final OrderProgressMapper progress;
    private final FulfillmentApi fulfillment;
    private final SysConfig config;
    private final AuditApi audit;
    private final IdGenerator ids;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    OrderCancelService(
            OrderLines orders,
            OrderViews views,
            OrderActionPolicy policy,
            OrderProgressMapper progress,
            FulfillmentApi fulfillment,
            SysConfig config,
            AuditApi audit,
            IdGenerator ids,
            ApplicationEventPublisher events,
            Clock clock) {
        this.orders = orders;
        this.views = views;
        this.policy = policy;
        this.progress = progress;
        this.fulfillment = fulfillment;
        this.config = config;
        this.audit = audit;
        this.ids = ids;
        this.events = events;
        this.clock = clock;
    }

    /** @return 取消请求号 */
    @Transactional
    public String requestCancel(TradeOrderRow o, OperatorType operatorType, Long operatorId, String reasonText) {
        if (o.cancelRequestNo != null) {
            return o.cancelRequestNo; // 幂等
        }
        // 取消请求期间日志带子单业务身份（MDC biz_code，A7，platform-spi #62）
        try (BizLogContext.Scope ignored = BizLogContext.open(o.bizCode)) {
            return requestCancelInScope(o, operatorType, operatorId, reasonText);
        }
    }

    private String requestCancelInScope(
            TradeOrderRow o, OperatorType operatorType, Long operatorId, String reasonText) {
        ParentOrderRow p = orders.parent(o.parentOrderNo);
        Instant now = clock.instant();
        boolean ops = operatorType == OperatorType.OPS;
        if (!"WAIT_SHIP".equals(o.status) || o.outboundAt != null) {
            // 已出库或已发货：转退货流程（契约 BuyerOrderApi.cancel 规定 TRADE_CANCEL_NOT_ALLOWED）
            throw new BizException(TradeError.TRADE_CANCEL_NOT_ALLOWED);
        }
        // 自提刚交货或骑手刚取走、出库事件还没到时订单仍是待发货：直接问履约（cn-#144、cn-#170）
        if (("PICKUP".equals(o.shipMode) || "INSTANT".equals(o.shipMode))
                && fulfillment.listDeliveries(o.orderNo).stream()
                        .anyMatch(
                                d -> d.status() == DeliveryStatus.SHIPPED || d.status() == DeliveryStatus.DELIVERED)) {
            throw new BizException(TradeError.TRADE_CANCEL_NOT_ALLOWED);
        }
        policy.check(
                ops ? OrderActionCodes.CANCEL_BY_OPS : OrderActionCodes.CANCEL_AFTER_PAY,
                views.context(o, p, false),
                ops ? Viewer.OPS : Viewer.BUYER,
                now);
        CancelRequestReason reason = ops
                ? CancelRequestReason.OPS_CANCEL
                : reasonFor(o.paidAt == null ? null : o.paidAt.toInstant(ZoneOffset.UTC), now, coolingPeriod());
        return publishRequest(o, operatorType, operatorId, reasonText, reason, now);
    }

    /**
     * 系统发起的付款后取消（早期欺诈预警，迭代 4；交易“消费 EarlyFraudWarningReceived：子单未出库则发 OrderCancelRequested”）：
     * 不经买家 / 运营的可执行操作判定（拒付暂停、已有售后等不影响风控取消），只要求子单待发货、未出库、尚无取消请求。
     *
     * @return 取消请求号；不满足条件（已出库、已发货、已关闭）返回 null，由调用方转人工复核
     */
    @Transactional
    public String requestSystemCancel(TradeOrderRow o, CancelRequestReason reason, String note) {
        if (o.cancelRequestNo != null) {
            return o.cancelRequestNo;
        }
        if (!"WAIT_SHIP".equals(o.status) || o.outboundAt != null) {
            return null;
        }
        return publishRequest(o, OperatorType.SYSTEM, null, note, reason, clock.instant());
    }

    /**
     * 付款后取消申请：子单按条件更新记申请单号（已有申请的返回原申请号；系统发起且不可申请时返回 null，其余报不允许取消），
     * 记状态日志并发 OrderCancelRequested（售后据此建系统售后单处理退款）；运营发起的另记审计。返回申请单号。
     */
    private String publishRequest(
            TradeOrderRow o,
            OperatorType operatorType,
            Long operatorId,
            String reasonText,
            CancelRequestReason reason,
            Instant now) {
        boolean ops = operatorType == OperatorType.OPS;
        String requestNo = "CR" + ids.nextId();
        LocalDateTime nowDb = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        if (progress.requestCancel(o.orderNo, requestNo, reason.name(), nowDb) == 0) {
            TradeOrderRow cur = orders.requireOrder(o.orderNo);
            if (cur.cancelRequestNo != null) {
                return cur.cancelRequestNo;
            }
            if (operatorType == OperatorType.SYSTEM) {
                return null;
            }
            throw new BizException(TradeError.TRADE_CANCEL_NOT_ALLOWED);
        }
        orders.log(
                o.orderNo,
                o.status,
                o.status,
                OrderTrigger.CANCEL_AFTER_PAY.name(),
                operatorType.name(),
                operatorId,
                reason.name() + (reasonText == null || reasonText.isBlank() ? "" : ": " + truncate(reasonText)),
                nowDb);
        List<Long> itemIds = orders.itemsOf(o.orderNo).stream()
                .map((OrderItemRow i) -> i.itemId)
                .toList();
        events.publishEvent(new OrderCancelRequested(
                UUID.randomUUID().toString(),
                o.orderNo,
                now,
                o.orderNo,
                o.parentOrderNo,
                o.userId,
                o.sellerId,
                itemIds,
                reason.name(),
                requestNo,
                o.bizCode));
        if (ops) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("requestNo", requestNo);
            detail.put("reason", reason.name());
            audit.record(new AuditApi.AuditRecordCommand(
                    null,
                    "ADMIN",
                    operatorId == null ? 0 : operatorId,
                    o.sellerId,
                    "trade.order.cancel_by_ops",
                    "ORDER",
                    o.orderNo,
                    detail,
                    reasonText,
                    null));
        }
        return requestNo;
    }

    Duration coolingPeriod() {
        return coolingPeriod(config);
    }

    /** 付款后冷静期（sys_config trade.cancel.cooling-period，默认 30 分钟）；订单详情的 CANCEL_AFTER_PAY 截止时间用同一口径。 */
    static Duration coolingPeriod(SysConfig config) {
        return config.getDuration("trade.cancel.cooling-period", Duration.ofMinutes(30));
    }

    static CancelRequestReason reasonFor(Instant paidAt, Instant now, Duration cooling) {
        return paidAt != null && now.isBefore(paidAt.plus(cooling))
                ? CancelRequestReason.BUYER_CANCEL_IN_COOLING
                : CancelRequestReason.BUYER_CANCEL_REQUEST;
    }

    static String truncate(String s) {
        return s.length() > 200 ? s.substring(0, 200) : s;
    }
}
