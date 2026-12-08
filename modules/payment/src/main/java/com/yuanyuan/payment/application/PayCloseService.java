package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentQueryResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.payment.api.CloseOutcome;
import com.yuanyuan.payment.domain.PaymentMappings;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 关单前的支付侧确认（支付“关单与迟到的支付”；专题“交易状态机与钱货一致性”锁点 tryClose）：
 *
 * <ol>
 *   <li>没有支付单（从未发起支付）：写一张 CLOSED 的墓碑支付单，防止此后用仍在有效期内的旧 payableToken 发起支付（变更 #62），返回 CLOSABLE
 *   <li>已支付 → PAYING；已关闭 → CLOSABLE（幂等）
 *   <li>未终结的尝试（含可被前端再次确认的 FAILED）先查询：已成功 → 按“只认一笔成功”推进并返回 PAYING；渠道处理中 → PAYING；
 *       3DS 进行中（requires_action）→ 截止 + 10 分钟内 PAYING，之后视为放弃并取消；其余调渠道取消，取消失败（如刚成功）→ 刷新后 PAYING；
 *       渠道不可用 → PAYING（交易 5 分钟后重试）。详见 {@link #settle}
 *   <li>全部终结且无成功：条件更新 WAIT_PAY → CLOSED，返回 CLOSABLE。此后到达的成功由 {@link PaymentResultProcessor#succeed} 自动退款
 * </ol>
 * 渠道调用不在数据库事务内；关闭时再锁支付单核对尝试，期间出现新尝试或成功则返回 PAYING。
 */
@Component
class PayCloseService {

    private static final Logger log = LoggerFactory.getLogger(PayCloseService.class);
    /** 截止后仍停在 requires_action 多久视为买家放弃 3DS（与交易关单顺延 2 × 5 分钟对齐，见 {@link #actionAbandoned}）。 */
    static final Duration ABANDONED_ACTION_WINDOW = Duration.ofMinutes(10);

    private final PaySupport s;
    private final PayOrderMapper orders;
    private final PayTransactionMapper txns;
    private final ChannelPaymentApi channels;
    private final PaymentResultProcessor results;

    PayCloseService(
            PaySupport s,
            PayOrderMapper orders,
            PayTransactionMapper txns,
            ChannelPaymentApi channels,
            PaymentResultProcessor results) {
        this.s = s;
        this.orders = orders;
        this.txns = txns;
        this.channels = channels;
        this.results = results;
    }

    CloseOutcome tryClose(String parentOrderNo, String reason) {
        return tryClose(parentOrderNo, reason, "");
    }

    /** @param bizCode 父单业务身份（平台 SPI A4）：只用于从未发起支付时落的墓碑行；已有支付单不改 */
    CloseOutcome tryClose(String parentOrderNo, String reason, String bizCode) {
        PayOrderRow order = orders.findByParent(parentOrderNo);
        if (order == null) {
            order = tombstone(parentOrderNo, reason, bizCode);
        }
        if ("CLOSED".equals(order.status)) {
            return CloseOutcome.CLOSABLE;
        }
        if ("PAID".equals(order.status)) {
            return CloseOutcome.PAYING;
        }
        boolean paying = false;
        for (PayTransactionRow t : txns.listByPayNo(order.payNo)) {
            if (!settle(t, order)) {
                paying = true;
            }
        }
        if (paying) {
            return CloseOutcome.PAYING;
        }
        String payNo = order.payNo;
        return s.tx(st -> {
            PayOrderRow o = orders.lockByPayNo(payNo);
            if ("CLOSED".equals(o.status)) {
                return CloseOutcome.CLOSABLE;
            }
            if ("PAID".equals(o.status)) {
                return CloseOutcome.PAYING;
            }
            List<PayTransactionRow> all = txns.listByPayNo(payNo);
            boolean open = all.stream().anyMatch(t -> !"CANCELED".equals(t.status) && !"FAILED".equals(t.status));
            if (open) {
                return CloseOutcome.PAYING;
            }
            orders.markClosed(o.id, o.version, reason, s.nowUtc());
            log.info("pay order closed: payNo={} reason={}", payNo, reason);
            return CloseOutcome.CLOSABLE;
        });
    }

    /**
     * 按渠道当前状态决定该尝试能否让出关单（@return true 表示已终结且未成功，可关单）：
     *
     * <ul>
     *   <li>SUCCEEDED → 按“只认一笔成功”推进，不可关；PROCESSING（异步到账、requires_capture 等）→ 等渠道结果，不可关
     *   <li>CANCELED → 可关；REQUIRES_PAYMENT_METHOD / FAILED（确认失败、或从未完成确认）→ 没有进行中的买家动作，取消后可关
     *   <li>REQUIRES_ACTION（3DS 进行中）→ 截止 + {@link #ABANDONED_ACTION_WINDOW} 之前不打断（买家可能仍在验证）；之后视为放弃，
     *       按 Stripe 建议取消 PaymentIntent 后可关（review 跟进 B，变更 iteration-4 #180）
     * </ul>
     * 取消与到账竞态：取消被渠道以“状态不允许”拒绝（多半刚成功）时重新查询并推进（成功则发 PaySucceeded，交易按已支付处理），本次返回不可关。
     */
    private boolean settle(PayTransactionRow t, PayOrderRow order) {
        switch (t.status) {
            case "SUCCEEDED" -> {
                return false;
            }
            case "CANCELED" -> {
                return true;
            }
            default -> {
                // CREATED / PROCESSING / FAILED
            }
        }
        if (t.channelPaymentId == null) {
            // 还没建渠道单：只在仍未绑定时取消（变更 iteration-5 #840）。发起支付恰好刚绑定时取消不了，按渠道状态处理（本次返回 PAYING，
            // 交易 5 分钟后再试时走下面的查询）；原来按版本重读后取消，会把买家刚拿到前端动作的尝试取消掉
            if (results.cancelIfUnbound(t.txnNo) == PaymentResultProcessor.Outcome.CANCELED) {
                return true;
            }
            PayTransactionRow cur = txns.findByTxnNo(t.txnNo);
            return cur != null && "CANCELED".equals(cur.status);
        }
        try {
            ChannelPaymentQueryResult q = channels.queryPayment(t.provider, t.channelPaymentId);
            results.apply(t.txnNo, q);
            switch (q.status()) {
                case SUCCEEDED, PROCESSING -> {
                    return false;
                }
                case CANCELED -> {
                    return true;
                }
                case REQUIRES_ACTION -> {
                    if (!actionAbandoned(order)) {
                        return false;
                    }
                    log.warn("tryClose: txn {} still requires_action after the deadline window, canceling", t.txnNo);
                }
                case REQUIRES_PAYMENT_METHOD, FAILED -> {
                    // 无进行中的买家动作：取消
                }
            }
            channels.cancelPayment(t.provider, t.channelPaymentId);
            results.cancel(t.txnNo);
            return true;
        } catch (BizException e) {
            if (ChannelPaymentError.CHANNEL_PAYMENT_STATE.code().equals(e.code())) {
                try {
                    results.apply(t.txnNo, channels.queryPayment(t.provider, t.channelPaymentId));
                } catch (BizException ignored) {
                    // 下次 tryClose 再查
                }
            }
            log.warn("tryClose: txn {} not settled ({}), report PAYING", t.txnNo, e.code());
            return false;
        }
    }

    /**
     * 3DS 是否已被放弃：当前时间 ≥ 支付截止 + 窗口。交易在截止（+ 宽限）后调 tryClose，PAYING 时每 5 分钟顺延、最多 2 次
     * （OrderCloseService.RETRY_DELAY × MAX_RETRIES = 10 分钟），窗口取 10 分钟，保证第 3 次调用即可取消并关单，不落入人工。
     */
    private boolean actionAbandoned(PayOrderRow order) {
        Instant deadline = PaymentMappings.instant(order.expireAt);
        return deadline == null || !s.now().isBefore(deadline.plus(ABANDONED_ACTION_WINDOW));
    }

    private PayOrderRow tombstone(String parentOrderNo, String reason, String bizCode) {
        return s.tx(st -> {
            PayOrderRow r = new PayOrderRow();
            r.id = s.ids.nextId();
            r.payNo = s.no("PAY");
            r.parentOrderNo = parentOrderNo;
            r.bizType = "NORMAL";
            r.bizCode = bizCode == null ? "" : bizCode;
            r.payerType = "BUYER";
            r.userId = 0L;
            r.amount = BigDecimal.ZERO;
            r.currency = SiteContext.currencyCode();
            r.status = "CLOSED";
            r.expireAt = s.nowUtc();
            r.closedAt = s.nowUtc();
            r.closeReason = reason;
            r.createdAt = s.nowUtc();
            r.updatedAt = r.createdAt;
            orders.insertIgnore(r);
            return orders.findByParent(parentOrderNo);
        });
    }
}
