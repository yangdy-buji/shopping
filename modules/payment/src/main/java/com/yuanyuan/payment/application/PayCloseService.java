package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.common.BizException;
import com.yuanyuan.payment.api.CloseOutcome;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import java.math.BigDecimal;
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
 *   <li>未终结的尝试（含可被前端再次确认的 FAILED）先查询：已成功 → 按“只认一笔成功”推进并返回 PAYING；处理中（3DS）→ PAYING；
 *       其余调渠道取消，取消失败（如刚成功）→ 刷新后 PAYING；渠道不可用 → PAYING（交易 5 分钟后重试）
 *   <li>全部终结且无成功：条件更新 WAIT_PAY → CLOSED，返回 CLOSABLE。此后到达的成功由 {@link PaymentResultProcessor#succeed} 自动退款
 * </ol>
 * 渠道调用不在数据库事务内；关闭时再锁支付单核对尝试，期间出现新尝试或成功则返回 PAYING。
 */
@Component
class PayCloseService {

    private static final Logger log = LoggerFactory.getLogger(PayCloseService.class);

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
        PayOrderRow order = orders.findByParent(parentOrderNo);
        if (order == null) {
            order = tombstone(parentOrderNo, reason);
        }
        if ("CLOSED".equals(order.status)) {
            return CloseOutcome.CLOSABLE;
        }
        if ("PAID".equals(order.status)) {
            return CloseOutcome.PAYING;
        }
        boolean paying = false;
        for (PayTransactionRow t : txns.listByPayNo(order.payNo)) {
            if (!settle(t)) {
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

    /** @return true 表示该尝试已终结且未成功（可关单）。 */
    private boolean settle(PayTransactionRow t) {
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
            results.cancel(t.txnNo);
            return true;
        }
        try {
            results.apply(t.txnNo, channels.queryPayment(t.provider, t.channelPaymentId));
            PayTransactionRow cur = txns.findByTxnNo(t.txnNo);
            if ("SUCCEEDED".equals(cur.status) || "PROCESSING".equals(cur.status)) {
                return false;
            }
            if ("CANCELED".equals(cur.status)) {
                return true;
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

    private PayOrderRow tombstone(String parentOrderNo, String reason) {
        return s.tx(st -> {
            PayOrderRow r = new PayOrderRow();
            r.id = s.ids.nextId();
            r.payNo = s.no("PAY");
            r.parentOrderNo = parentOrderNo;
            r.bizType = "NORMAL";
            r.payerType = "BUYER";
            r.userId = 0L;
            r.amount = BigDecimal.ZERO;
            r.currency = "USD";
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
