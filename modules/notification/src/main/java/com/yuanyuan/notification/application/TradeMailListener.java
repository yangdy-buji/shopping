package com.yuanyuan.notification.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.payment.PaySucceeded;
import com.yuanyuan.events.payment.RefundSucceeded;
import com.yuanyuan.events.trade.OrderCreated;
import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import com.yuanyuan.notification.infrastructure.OrderDigestMapper;
import com.yuanyuan.notification.infrastructure.OrderDigestRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * 交易邮件（通知与统计 §2；设计变更 iteration-2 #30）：
 * <ul>
 *   <li>ORDER_CONFIRMED（含收据）：OrderPaid 按子单到达，先在 notification_order_digest 登记子单摘要，收齐 orderCountInParent 个子单、
 *       且已收到同父单 PaySucceeded 的支付方式摘要后，按父单发一封；两类事件都可能是最后到达者，都会尝试发送，发送按 requestId（ORDER_CONFIRMED:父单号）幂等</li>
 *   <li>PAID_AFTER_CLOSED：说明订单已关闭、款项自动原路退回；由 RefundSucceeded（PAID_AFTER_CLOSED）触发，买家取自 OrderCreated 登记</li>
 * </ul>
 * 映射以 event_template_mapping 为准（停用即不发）；收件地址经 RecipientResolver 由用户模块解析，本模块不留存邮箱，发送日志只存地址哈希。
 */
@Component
class TradeMailListener {

    private static final Logger log = LoggerFactory.getLogger(TradeMailListener.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("America/Los_Angeles");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US);

    private final ConsumedEventGuard guard;
    private final OrderDigestMapper digests;
    private final EventTemplateMappingMapper mappings;
    private final NotificationSendApi sender;
    private final RecipientResolver recipients;
    private final IdGenerator ids;
    private final Clock clock;
    private final String buyerBaseUrl;

    TradeMailListener(
            ConsumedEventGuard guard,
            OrderDigestMapper digests,
            EventTemplateMappingMapper mappings,
            NotificationSendApi sender,
            RecipientResolver recipients,
            IdGenerator ids,
            Clock clock,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String buyerBaseUrl) {
        this.guard = guard;
        this.digests = digests;
        this.mappings = mappings;
        this.sender = sender;
        this.recipients = recipients;
        this.ids = ids;
        this.clock = clock;
        this.buyerBaseUrl = buyerBaseUrl;
    }

    /** 子单摘要（只含商品标题与金额，不含收件地址与卡号）。 */
    record OrderDigest(
            String orderNo,
            List<Line> lines,
            String itemAmount,
            String discountAmount,
            String freightAmount,
            String taxAmount,
            String regulatoryFeeAmount,
            String payAmount,
            boolean taxEstimated,
            Instant paidAt) {}

    record Line(String title, String quantity, String payAmount) {}

    record PaymentDigest(String brief) {}

    @ApplicationModuleListener
    void on(OrderPaid e) {
        if (!guard.firstTime(e.eventId(), "notification.orderPaid")) {
            return;
        }
        List<Line> lines = new ArrayList<>();
        for (OrderLineBrief l : e.lines()) {
            lines.add(new Line(l.title(), l.quantity().toString(), l.payAmount().toPlainString()));
        }
        OrderDigest d = new OrderDigest(
                e.bizNo(),
                lines,
                e.itemAmount().toPlainString(),
                e.discountAmount().toPlainString(),
                e.freightAmount().toPlainString(),
                e.taxAmount().toPlainString(),
                e.regulatoryFeeAmount().toPlainString(),
                e.payAmount().toPlainString(),
                e.taxEstimated(),
                e.paidAt());
        digests.insertIgnore(
                ids.nextId(),
                e.parentOrderNo(),
                e.bizNo(),
                "ORDER",
                e.userId(),
                e.orderCountInParent(),
                JSON.writeValueAsString(d),
                now());
        afterCommit(e.parentOrderNo());
    }

    @ApplicationModuleListener
    void on(PaySucceeded e) {
        if (!"NORMAL".equals(e.bizType()) || !guard.firstTime(e.eventId(), "notification.paySucceeded")) {
            return;
        }
        String brief = e.cardLast4() == null || e.cardLast4().isBlank()
                ? label(e.method())
                : (e.cardBrand() == null ? "Card" : label(e.cardBrand())) + " ending in " + e.cardLast4();
        digests.insertIgnore(
                ids.nextId(),
                e.parentOrderNo(),
                "",
                "PAYMENT",
                0,
                0,
                JSON.writeValueAsString(new PaymentDigest(brief)),
                now());
        afterCommit(e.parentOrderNo());
    }

    /**
     * 登记在本事务提交后再判断是否收齐：并发的 OrderPaid / PaySucceeded 各自在事务内看不到对方未提交的行，
     * 提交后再读，最后提交的一方一定能看到全部登记。
     */
    private void afterCommit(String parentOrderNo) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        trySendConfirmation(parentOrderNo);
                    } catch (RuntimeException ex) {
                        log.warn("order confirmation send failed: parent={}", parentOrderNo, ex);
                    }
                }
            });
        } else {
            trySendConfirmation(parentOrderNo);
        }
    }

    /** 收齐全部子单与支付方式摘要后按父单发一封 ORDER_CONFIRMED。 */
    void trySendConfirmation(String parentOrderNo) {
        List<OrderDigestRow> rows = digests.selectList(new QueryWrapper<OrderDigestRow>()
                .eq("parent_order_no", parentOrderNo)
                .orderByAsc("id"));
        List<OrderDigestRow> orders =
                rows.stream().filter(r -> "ORDER".equals(r.kind)).toList();
        Optional<OrderDigestRow> payment =
                rows.stream().filter(r -> "PAYMENT".equals(r.kind)).findFirst();
        if (orders.isEmpty() || payment.isEmpty() || orders.size() < orders.getFirst().expectedCount) {
            return;
        }
        List<String> templates = mappings.templates("OrderPaid", "BUYER");
        if (!templates.contains("ORDER_CONFIRMED")) {
            return;
        }
        long userId = orders.getFirst().userId;
        Optional<RecipientResolver.Recipient> to = recipients.resolve(userId);
        if (to.isEmpty() || to.get().email() == null) {
            log.info("order confirmation skipped, no recipient: parent={}", parentOrderNo);
            return;
        }
        List<OrderDigest> subs = orders.stream()
                .map(r -> JSON.readValue(r.payload, OrderDigest.class))
                .toList();
        PaymentDigest pay = JSON.readValue(payment.get().payload, PaymentDigest.class);
        sender.sendNow(new NotificationSendApi.SendNowCommand(
                "ORDER_CONFIRMED:" + parentOrderNo,
                "ORDER_CONFIRMED",
                "EMAIL",
                "BUYER",
                userId,
                to.get().email(),
                confirmationVariables(parentOrderNo, subs, pay.brief(), buyerBaseUrl)));
    }

    static Map<String, String> confirmationVariables(
            String parentOrderNo, List<OrderDigest> subs, String paymentBrief, String baseUrl) {
        BigDecimal item = BigDecimal.ZERO;
        BigDecimal discount = BigDecimal.ZERO;
        BigDecimal freight = BigDecimal.ZERO;
        BigDecimal tax = BigDecimal.ZERO;
        BigDecimal reg = BigDecimal.ZERO;
        BigDecimal total = BigDecimal.ZERO;
        boolean estimated = false;
        StringBuilder items = new StringBuilder();
        Instant paidAt = null;
        for (int i = 0; i < subs.size(); i++) {
            OrderDigest d = subs.get(i);
            if (subs.size() > 1) {
                items.append("Shipment ")
                        .append(i + 1)
                        .append(" of ")
                        .append(subs.size())
                        .append(":\n");
            }
            for (Line l : d.lines()) {
                items.append("- ")
                        .append(l.title())
                        .append(" x ")
                        .append(l.quantity())
                        .append("  ")
                        .append(usd(new BigDecimal(l.payAmount())))
                        .append('\n');
            }
            item = item.add(new BigDecimal(d.itemAmount()));
            discount = discount.add(new BigDecimal(d.discountAmount()));
            freight = freight.add(new BigDecimal(d.freightAmount()));
            tax = tax.add(new BigDecimal(d.taxAmount()));
            reg = reg.add(new BigDecimal(d.regulatoryFeeAmount()));
            total = total.add(new BigDecimal(d.payAmount()));
            estimated |= d.taxEstimated();
            if (paidAt == null) {
                paidAt = d.paidAt();
            }
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("parentOrderNo", parentOrderNo);
        v.put("paidAt", paidAt == null ? "" : DATE.format(paidAt.atZone(BUSINESS_ZONE)));
        v.put("shipmentNote", subs.size() > 1 ? "Your order will arrive in " + subs.size() + " shipments." : "");
        v.put("itemsText", items.toString().stripTrailing());
        v.put("itemAmount", usd(item));
        v.put("discountAmount", discount.signum() == 0 ? usd(BigDecimal.ZERO) : "-" + usd(discount));
        v.put("freightAmount", usd(freight));
        v.put("taxAmount", usd(tax));
        v.put("taxNote", estimated ? " (estimated)" : "");
        v.put("regulatoryFeeLine", reg.signum() == 0 ? "" : "State fees: " + usd(reg) + "\n");
        v.put("payAmount", usd(total));
        v.put("paymentMethod", paymentBrief == null ? "" : paymentBrief);
        v.put("orderUrl", baseUrl + "/orders/" + subs.getFirst().orderNo());
        return v;
    }

    /** 下单时登记父单号 → 买家（退款事件不带买家）。 */
    @ApplicationModuleListener
    void on(OrderCreated e) {
        if (!guard.firstTime(e.eventId(), "notification.orderCreated")) {
            return;
        }
        digests.insertIgnore(ids.nextId(), e.bizNo(), "", "CREATED", e.userId(), 0, "{}", now());
    }

    /** 关单后到账：支付侧全额自动退款（RefundSucceeded，refundBizType = PAID_AFTER_CLOSED）后给买家发说明邮件（决定 #63）。 */
    @ApplicationModuleListener
    void on(RefundSucceeded e) {
        if (!"PAID_AFTER_CLOSED".equals(e.refundBizType())
                || !guard.firstTime(e.eventId(), "notification.paidAfterClosed")) {
            return;
        }
        if (!mappings.templates("RefundSucceeded", "BUYER").contains("PAID_AFTER_CLOSED")) {
            return;
        }
        OrderDigestRow created = digests.selectOne(new QueryWrapper<OrderDigestRow>()
                .eq("parent_order_no", e.parentOrderNo())
                .eq("order_no", "")
                .eq("kind", "CREATED"));
        if (created == null) {
            log.warn("paid-after-closed mail skipped, buyer unknown: parent={}", e.parentOrderNo());
            return;
        }
        Optional<RecipientResolver.Recipient> to = recipients.resolve(created.userId);
        if (to.isEmpty() || to.get().email() == null) {
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("parentOrderNo", e.parentOrderNo());
        v.put("paidAmount", usd(e.amount().amount()));
        v.put("shopUrl", buyerBaseUrl);
        sender.sendNow(new NotificationSendApi.SendNowCommand(
                "PAID_AFTER_CLOSED:" + e.parentOrderNo(),
                "PAID_AFTER_CLOSED",
                "EMAIL",
                "BUYER",
                created.userId,
                to.get().email(),
                v));
    }

    static String usd(BigDecimal amount) {
        return "$" + Money.usd(amount).toPlainString();
    }

    static String label(String code) {
        if (code == null || code.isBlank()) {
            return "Card";
        }
        String s = code.replace('_', ' ').toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder();
        for (String w : s.split(" ")) {
            if (!w.isEmpty()) {
                out.append(Character.toUpperCase(w.charAt(0)))
                        .append(w.substring(1))
                        .append(' ');
            }
        }
        return out.toString().trim();
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
