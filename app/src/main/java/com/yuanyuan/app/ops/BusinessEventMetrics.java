package com.yuanyuan.app.ops;

import com.yuanyuan.events.payment.DisputeClosed;
import com.yuanyuan.events.payment.DisputeOpened;
import com.yuanyuan.events.payment.EarlyFraudWarningReceived;
import com.yuanyuan.events.payment.PayFailed;
import com.yuanyuan.events.payment.PaySucceeded;
import com.yuanyuan.events.payment.RefundFailed;
import com.yuanyuan.events.payment.RefundSucceeded;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.events.trade.OrderCreated;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Set;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 业务指标（“非功能与安全基线”§5：每分钟下单数与金额、支付成功率、退款数）由领域事件计数，不侵入各模块：
 * <ul>
 *   <li>{@code shop_orders_created_total}（父单）、{@code shop_orders_created_amount_total}（应付金额，美元，仅用于看板）、
 *       {@code shop_orders_closed_total}
 *   <li>{@code shop_payments_total{outcome, reason}}：outcome = succeeded / failed；reason 为失败原因。
 *       技术口径成功率排除 {@link #BUSINESS_DECLINES}（卡拒绝、风控拦截等），见告警规则
 *   <li>{@code shop_refunds_total{outcome, permanent}}
 *   <li>拒付（迭代 4 收尾，变更 iteration-4 #131）：{@code shop_disputes_opened_total{reason}}（正式拒付开立，发卡行问询不计）、
 *       {@code shop_disputes_closed_total{outcome}}（WON / LOST / ACCEPTED；败诉 = LOST + ACCEPTED）、
 *       {@code shop_early_fraud_warnings_total}；告警“拒付激增”按 24 小时开立数 / 支付成功数（Stripe 0.75% 预警线）
 * </ul>
 * 平台 SPI A7（platform-spi #63）：下单、关单、支付、退款计数加 {@code biz} 标签（业务身份，见 {@link #biz}）；看板与告警按
 * {@code sum} / {@code sum by (outcome…)} 聚合，加标签不断档。
 * 用普通同步监听（不进事件发布登记），在发布事务提交后计数，回滚的不计。金额换算成 double 只用于指标展示，不参与任何计算。
 */
@Component
class BusinessEventMetrics {

    /** 支付失败中属于买家或风控原因（不计入技术口径失败）的原因码。 */
    static final Set<String> BUSINESS_DECLINES = Set.of(
            "CARD_DECLINED", "INSUFFICIENT_FUNDS", "AUTH_FAILED", "AUTH_REQUIRED", "EXPIRED_CARD", "RISK_BLOCKED");

    /** Stripe 拒付原因（标签取值收敛，未知原因记 other）。 */
    static final Set<String> DISPUTE_REASONS = Set.of(
            "bank_cannot_process",
            "check_returned",
            "credit_not_processed",
            "customer_initiated",
            "debit_not_authorized",
            "duplicate",
            "fraudulent",
            "general",
            "incorrect_account_details",
            "insufficient_funds",
            "noncompliant",
            "product_not_received",
            "product_unacceptable",
            "subscription_canceled",
            "unrecognized");

    static final Set<String> DISPUTE_OUTCOMES = Set.of("WON", "LOST", "ACCEPTED");

    static final String UNKNOWN_BIZ = "unknown";

    private final MeterRegistry registry;

    BusinessEventMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    /** 测试单不计入业务指标（变更 iteration-5 #1056）。 */
    @EventListener
    void on(OrderCreated e) {
        if (e.testOrder()) {
            return;
        }
        afterCommit(() -> {
            registry.counter("shop_orders_created", "biz", biz(e.bizCode())).increment();
            if (e.payAmount() != null) {
                registry.counter(
                                "shop_orders_created_amount",
                                "currency",
                                e.payAmount().currency().getCurrencyCode(),
                                "biz",
                                biz(e.bizCode()))
                        .increment(e.payAmount().amount().doubleValue());
            }
        });
    }

    @EventListener
    void on(OrderClosed e) {
        afterCommit(() ->
                registry.counter("shop_orders_closed", "biz", biz(e.bizCode())).increment());
    }

    @EventListener
    void on(PaySucceeded e) {
        afterCommit(() -> registry.counter(
                        "shop_payments",
                        "outcome",
                        "succeeded",
                        "reason",
                        "NONE",
                        "class",
                        "ok",
                        "biz",
                        biz(e.bizCode()))
                .increment());
    }

    @EventListener
    void on(PayFailed e) {
        String reason = e.failReason() == null ? "UNKNOWN" : e.failReason();
        String cls = BUSINESS_DECLINES.contains(reason) ? "business" : "technical";
        afterCommit(() -> registry.counter(
                        "shop_payments", "outcome", "failed", "reason", reason, "class", cls, "biz", biz(e.bizCode()))
                .increment());
    }

    @EventListener
    void on(RefundSucceeded e) {
        afterCommit(() -> registry.counter(
                        "shop_refunds", "outcome", "succeeded", "permanent", "false", "biz", biz(e.bizCode()))
                .increment());
    }

    @EventListener
    void on(RefundFailed e) {
        afterCommit(() -> registry.counter(
                        "shop_refunds",
                        "outcome",
                        "failed",
                        "permanent",
                        String.valueOf(e.permanent()),
                        "biz",
                        biz(e.bizCode()))
                .increment());
    }

    @EventListener
    void on(DisputeOpened e) {
        String reason = e.reason() != null && DISPUTE_REASONS.contains(e.reason()) ? e.reason() : "other";
        afterCommit(
                () -> registry.counter("shop_disputes_opened", "reason", reason).increment());
    }

    @EventListener
    void on(DisputeClosed e) {
        String outcome = e.outcome() != null && DISPUTE_OUTCOMES.contains(e.outcome()) ? e.outcome() : "OTHER";
        afterCommit(() ->
                registry.counter("shop_disputes_closed", "outcome", outcome).increment());
    }

    @EventListener
    void on(EarlyFraudWarningReceived e) {
        afterCommit(() -> registry.counter("shop_early_fraud_warnings").increment());
    }

    /**
     * 指标的业务身份标签（平台 SPI A7，platform-spi #63）：取值来自业务身份注册表（有限集合，基数可控）；空串（与订单无关、
     * A3–A4 之前登记的旧事件）记 {@value #UNKNOWN_BIZ}。OrderCreated 与支付事件是父单级值（各子单身份的公共祖先）。
     */
    static String biz(String bizCode) {
        return bizCode == null || bizCode.isBlank() ? UNKNOWN_BIZ : bizCode;
    }

    static void afterCommit(Runnable r) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    r.run();
                }
            });
        } else {
            r.run();
        }
    }
}
