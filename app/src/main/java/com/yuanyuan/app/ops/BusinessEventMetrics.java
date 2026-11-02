package com.yuanyuan.app.ops;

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
 * </ul>
 * 用普通同步监听（不进事件发布登记），在发布事务提交后计数，回滚的不计。金额换算成 double 只用于指标展示，不参与任何计算。
 */
@Component
class BusinessEventMetrics {

    /** 支付失败中属于买家或风控原因（不计入技术口径失败）的原因码。 */
    static final Set<String> BUSINESS_DECLINES = Set.of(
            "CARD_DECLINED", "INSUFFICIENT_FUNDS", "AUTH_FAILED", "AUTH_REQUIRED", "EXPIRED_CARD", "RISK_BLOCKED");

    private final MeterRegistry registry;

    BusinessEventMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    @EventListener
    void on(OrderCreated e) {
        afterCommit(() -> {
            registry.counter("shop_orders_created").increment();
            if (e.payAmount() != null) {
                registry.counter(
                                "shop_orders_created_amount",
                                "currency",
                                e.payAmount().currency().getCurrencyCode())
                        .increment(e.payAmount().amount().doubleValue());
            }
        });
    }

    @EventListener
    void on(OrderClosed e) {
        afterCommit(() -> registry.counter("shop_orders_closed").increment());
    }

    @EventListener
    void on(PaySucceeded e) {
        afterCommit(() -> registry.counter("shop_payments", "outcome", "succeeded", "reason", "NONE", "class", "ok")
                .increment());
    }

    @EventListener
    void on(PayFailed e) {
        String reason = e.failReason() == null ? "UNKNOWN" : e.failReason();
        String cls = BUSINESS_DECLINES.contains(reason) ? "business" : "technical";
        afterCommit(() -> registry.counter("shop_payments", "outcome", "failed", "reason", reason, "class", cls)
                .increment());
    }

    @EventListener
    void on(RefundSucceeded e) {
        afterCommit(() -> registry.counter("shop_refunds", "outcome", "succeeded", "permanent", "false")
                .increment());
    }

    @EventListener
    void on(RefundFailed e) {
        afterCommit(
                () -> registry.counter("shop_refunds", "outcome", "failed", "permanent", String.valueOf(e.permanent()))
                        .increment());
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
