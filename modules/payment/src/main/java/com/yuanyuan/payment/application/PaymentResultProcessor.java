package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentQueryResult;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.events.payment.PayFailed;
import com.yuanyuan.events.payment.PaySucceeded;
import com.yuanyuan.payment.api.FailReason;
import com.yuanyuan.payment.api.RefundBizType;
import com.yuanyuan.payment.domain.PaymentMappings;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PayRedis;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 支付尝试与支付单的状态推进（支付“webhook 处理”第 3 步、“关单与迟到的支付”、“只认一笔成功”）。webhook、同步确认结果、兜底查询、
 * tryClose 的查询结果都走这里；每个迁移一个独立事务，条件更新保证重复与乱序事件只生效一次：
 *
 * <ul>
 *   <li>成功：先锁支付单再锁尝试；校验渠道实收 = 尝试金额（不一致不推进，AMOUNT_MISMATCH 告警）→ 尝试 SUCCEEDED → 写 COLLECT 流水并发
 *       PayFlowRecorded → 支付单 WAIT_PAY → PAID 并发 PaySucceeded（只发一次）；支付单已关闭则对该笔自动全额退款 PAID_AFTER_CLOSED，
 *       已被另一笔支付则 DUPLICATE_PAYMENT（biz_no = txnNo），两种情况都不发 PaySucceeded（变更 #63）
 *   <li>失败：只从 CREATED / PROCESSING 迁到 FAILED 并发 PayFailed、累加失败计数；已成功的尝试收到失败（乱序）忽略
 *   <li>处理中：只从 CREATED 迁移；已成功 / 已失败的尝试收到 processing（乱序或旧事件）忽略
 * </ul>
 */
@Component
class PaymentResultProcessor {

    private static final Logger log = LoggerFactory.getLogger(PaymentResultProcessor.class);

    enum Outcome {
        PAID,
        LATE_REFUNDED,
        ALREADY,
        AMOUNT_MISMATCH,
        FAILED,
        PROCESSING,
        CANCELED,
        IGNORED,
        NOT_FOUND
    }

    private final PaySupport s;
    private final PayOrderMapper orders;
    private final PayTransactionMapper txns;
    private final RefundEngine refunds;
    private final PayRedis redis;
    private final PostPaymentService post;

    PaymentResultProcessor(
            PaySupport s,
            PayOrderMapper orders,
            PayTransactionMapper txns,
            RefundEngine refunds,
            PayRedis redis,
            PostPaymentService post) {
        this.s = s;
        this.orders = orders;
        this.txns = txns;
        this.refunds = refunds;
        this.redis = redis;
        this.post = post;
    }

    /** 按渠道查询结果推进（兜底查询、tryClose、同步确认成功后）。 */
    Outcome apply(String txnNo, ChannelPaymentQueryResult q) {
        return switch (q.status()) {
            case SUCCEEDED -> succeed(txnNo, q.amountReceived(), q.channelChargeId(), q.balanceTxnId());
            case FAILED -> {
                Outcome o = fail(txnNo, PaymentMappings.toFailReason(q.failReason()), q.channelFailCode());
                // 失败扣款的卡校验结果（变更 iteration-5 #805）：查询结果已在手，只写库
                s.afterCommit("card-checks " + txnNo, () -> post.afterFailed(txnNo, q));
                yield o;
            }
            case REQUIRES_ACTION, PROCESSING -> processing(txnNo);
            case CANCELED -> cancel(txnNo);
            // 可再次确认（复用中的 FAILED 尝试也处于此状态）：不据此判失败，失败以 payment_failed 事件或同步确认结果为准。
            // 本地 PROCESSING 而渠道已回到 requires_payment_method（失败事件丢失）时，由 tryClose 与再次发起支付取消该尝试（变更 iteration-4 #180、#181）
            case REQUIRES_PAYMENT_METHOD -> Outcome.IGNORED;
        };
    }

    /**
     * 支付成功入账（webhook、兜底查询与确认结果共用，幂等）：锁支付单与尝试，到账金额与尝试金额不一致时不推进（AMOUNT_MISMATCH）；
     * 否则尝试记成功、写 COLLECT 流水（零元除外）。尝试金额等于当前应付且支付单仍可付时记已付并发 PaySucceeded；关单后到账或重复支付
     * （含改价后的旧尝试）按全额自动退款。退款提交、手续费与保存卡在事务提交后执行。
     */
    Outcome succeed(String txnNo, Money received, String chargeId, String balanceTxnId) {
        List<String> refundAttempts = new ArrayList<>();
        Outcome out = s.tx(st -> {
            PayTransactionRow t0 = txns.findByTxnNo(txnNo);
            if (t0 == null) {
                return Outcome.NOT_FOUND;
            }
            PayOrderRow order = orders.lockByPayNo(t0.payNo);
            PayTransactionRow t = txns.lockByTxnNo(txnNo);
            if ("SUCCEEDED".equals(t.status)) {
                return Outcome.ALREADY;
            }
            Money amount = PaymentMappings.money(t.amount, t.currency);
            if (received != null && received.compareTo(amount) != 0) {
                log.error(
                        "payment amount mismatch: txn={} expected={} received={}",
                        txnNo,
                        amount.toPlainString(),
                        received.toPlainString());
                return Outcome.AMOUNT_MISMATCH;
            }
            boolean zero = amount.isZero();
            if (zero && (!"WAIT_PAY".equals(order.status) || t.amount.compareTo(order.amount) != 0)) {
                // 零元单的内部尝试（变更 iteration-5 #781）：支付单已关闭 / 已被支付 / 金额已变时不推进，也没有可退的钱
                log.warn("zero settle ignored: txn={} payOrderStatus={}", txnNo, order.status);
                return Outcome.IGNORED;
            }
            txns.markSucceeded(t.id, t.version, chargeId, balanceTxnId, s.nowUtc());
            String charge = chargeId != null ? chargeId : t.channelChargeId;
            // 金额为 0 不写 COLLECT 流水、不发 PayFlowRecorded：空分录会让账本校验失败反复重试（变更 iteration-4 #287、iteration-5 #781）
            if (!zero) {
                recordCollect(order, t, txnNo, amount, charge, balanceTxnId);
            }
            // 尝试金额须等于支付单当前应付（交易改价重签令牌后，旧尝试取消失败又扣款成功的情况按重复支付退款，支付单保持待支付）
            boolean amountMatches = t.amount.compareTo(order.amount) == 0;
            if (amountMatches && markPaidAndPublish(order, t, txnNo, amount, charge)) {
                return Outcome.PAID;
            }
            // 关单后到账或重复支付（含金额与当前应付不一致的旧尝试）：该笔全额自动退款，不占用订单货款的可退额度
            refundLateOrDuplicate(order, t, txnNo, amount, refundAttempts);
            return Outcome.LATE_REFUNDED;
        });
        refundAttempts.forEach(a -> s.afterCommit("refund " + a, () -> refunds.submit(a)));
        if (out == Outcome.PAID || out == Outcome.LATE_REFUNDED) {
            // 收款手续费与保存本次的卡（切片 P）：推进已在独立事务提交，渠道查询在事务外
            s.afterCommit("post-payment " + txnNo, () -> post.afterSucceeded(txnNo));
        }
        return out;
    }

    /** 写 COLLECT 资金流水（并发 PayFlowRecorded）；渠道参考号取扣款号，没有时取渠道单号。 */
    private void recordCollect(
            PayOrderRow order, PayTransactionRow t, String txnNo, Money amount, String charge, String balanceTxnId) {
        s.recordFlow(
                "COLLECT",
                1,
                amount,
                t.provider,
                charge != null ? charge : t.channelPaymentId,
                balanceTxnId,
                t.payNo,
                order.parentOrderNo,
                txnNo,
                "PAY",
                t.payNo,
                order.bizCode);
    }

    /** 支付单 WAIT_PAY → PAID（条件更新），生效时发 PaySucceeded 并返回 true；影响 0 行返回 false。 */
    private boolean markPaidAndPublish(
            PayOrderRow order, PayTransactionRow t, String txnNo, Money amount, String charge) {
        if (orders.markPaid(order.id, order.version, txnNo, t.amount, s.nowUtc(), s.nowUtc()) == 1) {
            s.publisher.publishEvent(new PaySucceeded(
                    DomainEvent.newEventId(),
                    order.parentOrderNo,
                    s.now(),
                    order.payNo,
                    order.parentOrderNo,
                    order.bizType,
                    order.payerType,
                    txnNo,
                    amount,
                    t.provider,
                    t.method,
                    charge,
                    t.cardBrand,
                    t.cardLast4,
                    null,
                    s.now(),
                    order.bizCode));
            return true;
        }
        return false;
    }

    /** 关单后到账（PAID_AFTER_CLOSED）或重复支付（DUPLICATE_PAYMENT）：建全额退款单，新建的尝试号留给事务提交后提交渠道。 */
    private void refundLateOrDuplicate(
            PayOrderRow order, PayTransactionRow t, String txnNo, Money amount, List<String> refundAttempts) {
        RefundBizType type =
                "CLOSED".equals(order.status) ? RefundBizType.PAID_AFTER_CLOSED : RefundBizType.DUPLICATE_PAYMENT;
        log.warn("late or duplicate payment: txn={} payOrderStatus={} -> refund {}", txnNo, order.status, type);
        RefundEngine.Created c = refunds.create(type, txnNo, t.payNo, txnNo, amount, type.name());
        if (c.attemptNo() != null) {
            refundAttempts.add(c.attemptNo());
        }
    }

    Outcome fail(String txnNo, FailReason reason, String channelFailCode) {
        FailReason r = reason == null ? FailReason.UNKNOWN : reason;
        PayTransactionRow failed = s.tx(st -> {
            PayTransactionRow t = txns.findByTxnNo(txnNo);
            if (t == null) {
                return null;
            }
            if (txns.markFailed(t.id, t.version, r.name(), channelFailCode, s.nowUtc()) == 0) {
                return null;
            }
            publishFailed(t, r);
            return t;
        });
        if (failed == null) {
            return txns.findByTxnNo(txnNo) == null ? Outcome.NOT_FOUND : Outcome.IGNORED;
        }
        countFailure(failed);
        return Outcome.FAILED;
    }

    /**
     * 渠道失败事件（webhook / 补拉）处理后：事务提交后查一次渠道记下失败扣款的卡校验结果（变更 iteration-5 #805）。重复事件只会重复合并同一结果。
     */
    void recordFailedCardChecks(String txnNo) {
        s.afterCommit("card-checks " + txnNo, () -> post.afterFailed(txnNo));
    }

    /** 风控拦截（riskTicket = BLOCK）：不调渠道，尝试置 FAILED(RISK_BLOCKED)，之后不再复用。 */
    Outcome riskBlock(String txnNo) {
        PayTransactionRow blocked = s.tx(st -> {
            PayTransactionRow t = txns.findByTxnNo(txnNo);
            if (txns.markRiskBlocked(t.id, t.version, s.nowUtc()) == 0) {
                return null;
            }
            publishFailed(t, FailReason.RISK_BLOCKED);
            return t;
        });
        if (blocked != null) {
            countFailure(blocked);
            return Outcome.FAILED;
        }
        return Outcome.IGNORED;
    }

    Outcome processing(String txnNo) {
        return s.tx(st -> {
            PayTransactionRow t = txns.findByTxnNo(txnNo);
            if (t == null) {
                return Outcome.NOT_FOUND;
            }
            return txns.markProcessing(t.id, t.version, s.nowUtc()) == 1 ? Outcome.PROCESSING : Outcome.IGNORED;
        });
    }

    Outcome cancel(String txnNo) {
        return s.tx(st -> {
            PayTransactionRow t = txns.findByTxnNo(txnNo);
            if (t == null) {
                return Outcome.NOT_FOUND;
            }
            return txns.markCanceled(t.id, t.version, s.nowUtc()) == 1 ? Outcome.CANCELED : Outcome.IGNORED;
        });
    }

    /** 只在仍未绑定渠道支付单时取消（关单用，变更 iteration-5 #840）；已绑定返回 IGNORED，调用方按渠道状态处理。 */
    Outcome cancelIfUnbound(String txnNo) {
        return s.tx(st -> txns.markCanceledIfUnbound(txnNo, s.nowUtc()) == 1 ? Outcome.CANCELED : Outcome.IGNORED);
    }

    /** 3DS 停在待验证：支付单仍待支付才发（变更 iteration-5 #323）；通知按父单去重，所以每轮重复发事件不会重复发信。 */
    void actionRequired(String txnNo) {
        s.tx(st -> {
            PayTransactionRow t = txns.findByTxnNo(txnNo);
            PayOrderRow o = t == null ? null : orders.findByPayNo(t.payNo);
            if (o != null && "WAIT_PAY".equals(o.status)) {
                s.publisher.publishEvent(new com.yuanyuan.events.payment.PaymentActionRequired(
                        DomainEvent.newEventId(),
                        o.parentOrderNo,
                        s.now(),
                        o.payNo,
                        o.parentOrderNo,
                        txnNo,
                        o.userId == null ? 0L : o.userId,
                        o.bizCode));
            }
            return null;
        });
    }

    private void publishFailed(PayTransactionRow t, FailReason r) {
        PayOrderRow o = orders.findByPayNo(t.payNo);
        s.publisher.publishEvent(new PayFailed(
                DomainEvent.newEventId(),
                o.parentOrderNo,
                s.now(),
                o.payNo,
                o.parentOrderNo,
                o.bizType,
                t.txnNo,
                r.name(),
                false,
                t.attemptNo == null ? 1 : t.attemptNo,
                o.userId == null ? 0L : o.userId,
                o.bizCode));
    }

    /** 失败计数（session / user / IP / 支付方式身份四个维度）；Redis 不可用时只记录告警，不影响状态推进。 */
    private void countFailure(PayTransactionRow t) {
        try {
            PayOrderRow o = orders.findByPayNo(t.payNo);
            redis.recordFailure(List.of(
                    new PayRedis.Dim("SESSION", t.sessionId),
                    new PayRedis.Dim("USER", o == null ? null : String.valueOf(o.userId)),
                    new PayRedis.Dim("IP", t.clientIp),
                    new PayRedis.Dim("FINGERPRINT", t.cardFingerprint)));
        } catch (RuntimeException e) {
            log.warn("pay failure counter unavailable: {}", e.toString());
        }
    }
}
