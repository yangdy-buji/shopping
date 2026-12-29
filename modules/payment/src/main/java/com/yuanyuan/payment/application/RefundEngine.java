package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelRefundCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelRefundResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.channel.payment.api.RefundChannelStatus;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.events.payment.RefundFailed;
import com.yuanyuan.events.payment.RefundSucceeded;
import com.yuanyuan.payment.api.PaymentError;
import com.yuanyuan.payment.api.RefundBizType;
import com.yuanyuan.payment.api.RefundExceptionAdminApi.Type;
import com.yuanyuan.payment.domain.PaymentMappings;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PaySplitMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import com.yuanyuan.payment.infrastructure.RefundMapper;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundAttemptRow;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundOrderRow;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 退款执行（支付“退款”）：退款单 (biz_type, biz_no) 唯一 → 按所属成功交易预留可退余额（实收 − 已退 − 退款中 − 拒付已扣回，拒付中暂停）
 * → 每次渠道请求新建 refund_attempt（attempt_no 作 Idempotency-Key）→ 结果以渠道同步返回、webhook 或兜底查询为准，
 * 成功写 REFUND 资金流水并发 RefundSucceeded，失败释放预留并发 RefundFailed。人工重试（PaymentAdminApi.retryRefund）随迭代 3。
 */
@Component
class RefundEngine {

    private static final Logger log = LoggerFactory.getLogger(RefundEngine.class);
    /** 渠道永久失败（卡已注销等）：转线下退款（线下流程随迭代 3 的 PaymentAdminApi）。 */
    /**
     * 永久失败（不再在线重试，转线下退款）：Stripe 卡已注销 / 挂失；PayPal 超过可退期限（180 天，REFUND_TIME_LIMIT_EXCEEDED，
     * 迭代 5 切片 5E 设计“超过 PayPal 可退期限时渠道拒绝，转线下退款并进客服待办”）。
     */
    private static final Set<String> PERMANENT =
            Set.of("expired_or_canceled_card", "lost_or_stolen_card", "REFUND_TIME_LIMIT_EXCEEDED");

    private final PaySupport s;
    private final PayOrderMapper orders;
    private final PayTransactionMapper txns;
    private final RefundMapper refunds;
    /**
     * 渠道暂时性错误（请求未被执行或结果未知，可按同一 attemptNo 重发）：5xx / 超时、限流、鉴权失败（修复密钥后自动恢复）、
     * 接入包不可用（PROVIDER_UNKNOWN，变更 iteration-5 #825）。后者在这里只可能是“包没加载 / 被停用”：退款单的 provider 取自
     * 已成功的支付流水，当时一定有效；判成失败会释放可退额度并通知售后“退款失败”，而钱其实只是暂时退不出去。
     * 按退避重发，超过上限转人工（RETRY_EXHAUSTED），预留不释放。
     */
    private static final Set<String> TRANSIENT = Set.of(
            ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE.code(),
            ChannelPaymentError.CHANNEL_PAYMENT_RATE_LIMITED.code(),
            ChannelPaymentError.CHANNEL_PAYMENT_AUTH_FAILED.code(),
            ChannelPaymentError.CHANNEL_PAYMENT_PROVIDER_UNKNOWN.code());
    /**
     * 自动重发上限与指数退避（1、2、4 … 分钟，单次最长 1 小时）：10 次合计约 5 小时，远小于 Stripe 幂等键 24 小时有效期——
     * 超过 24 小时再用同一 attemptNo 重发，渠道不再识别为同一请求，可能退两次。超限转人工（退款异常 RETRY_EXHAUSTED）。
     */
    static final int MAX_AUTO_RETRIES = 10;

    /**
     * 按原 attemptNo 重发的期限（review 2026-12-21 S3）：Stripe 幂等键只在首次请求后 24 小时内有效，过后同一 attemptNo 会被当成新请求、可能退两次
     * （设计“支付”页：超过 24 小时须先到渠道后台核对）。尝试建立即首次提交，以尝试建立时间计，留 1 小时余量。
     * 自动重发（含人工“重新提交”清零后的退避重发）与人工重新提交都用 {@link #resendWindowExpired} 判定，过期转人工核对。
     */
    static final Duration RESEND_WINDOW = Duration.ofHours(23);

    /** 超过重发期限转人工时记在退款异常上的代码。 */
    static final String IDEMPOTENCY_WINDOW_EXPIRED = "IDEMPOTENCY_WINDOW_EXPIRED";

    static final Duration RETRY_BASE = Duration.ofMinutes(1);
    static final Duration RETRY_CAP = Duration.ofHours(1);

    private final ChannelPaymentApi channels;
    private final RefundExceptions exceptions;
    private final SplitPayments splits;

    RefundEngine(
            PaySupport s,
            PayOrderMapper orders,
            PayTransactionMapper txns,
            RefundMapper refunds,
            ChannelPaymentApi channels,
            RefundExceptions exceptions,
            SplitPayments splits) {
        this.s = s;
        this.orders = orders;
        this.txns = txns;
        this.refunds = refunds;
        this.channels = channels;
        this.exceptions = exceptions;
        this.splits = splits;
    }

    record Created(RefundOrderRow refund, String attemptNo) {}

    /**
     * 在调用方事务内建退款单与首个尝试并预留可退余额；已存在（同一 (bizType, bizNo)）则返回原退款单、attemptNo 为空。
     * 渠道请求由调用方在事务提交后发起（{@link #submit}）。
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Created create(
            RefundBizType bizType, String bizNo, String payNo, String txnNo, Money amount, String reason) {
        return create(bizType, bizNo, payNo, txnNo, amount, reason, null);
    }

    /**
     * 整笔退掉一次支付（关单后到账、重复支付）。合单支付的钱在各商家账户里，按子单各建一张退款单，业务号用子单号。
     *
     * @return 新建的渠道尝试号，由调用方在事务提交后提交
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<String> refundWhole(RefundBizType bizType, PayTransactionRow t, String reason) {
        List<PaySplitMapper.PaySplitRow> parts = splits.ofTxn(t.txnNo);
        if (parts.isEmpty()) {
            Money full = PaymentMappings.money(t.amount, t.currency);
            Created c = create(bizType, t.txnNo, t.payNo, t.txnNo, full, reason);
            return c.attemptNo() == null ? List.of() : List.of(c.attemptNo());
        }
        List<String> out = new ArrayList<>();
        for (PaySplitMapper.PaySplitRow p : parts) {
            Money amount = PaymentMappings.money(p.amount, p.currency);
            Created c = create(bizType, p.splitNo, t.payNo, t.txnNo, amount, reason, p.orderNo);
            if (c.attemptNo() != null) {
                out.add(c.attemptNo());
            }
        }
        return out;
    }

    /** @param orderNo 退的交易子单，见 {@link SplitPayments#forRefund} */
    @Transactional(propagation = Propagation.MANDATORY)
    public Created create(
            RefundBizType bizType,
            String bizNo,
            String payNo,
            String txnNo,
            Money amount,
            String reason,
            String orderNo) {
        if (amount == null || !amount.isPositive()) {
            throw new BizException(PaymentError.PAY_REFUND_EXCEEDED);
        }
        RefundOrderRow existing = refunds.findByBiz(bizType.name(), bizNo);
        if (existing != null) {
            warnIfDifferent(existing, txnNo, amount);
            return new Created(existing, null);
        }
        PayTransactionRow t = txns.findByTxnNo(txnNo);
        if (t == null || !t.payNo.equals(payNo)) {
            throw new BizException(PaymentError.PAY_ORDER_NOT_FOUND);
        }
        // 内部“无需支付”（零元单）没有收款，可退为 0：显式拒绝，不进渠道（变更 iteration-5 #781）
        if (CheckoutPaymentService.INTERNAL.equals(t.provider)) {
            throw new BizException(PaymentError.PAY_REFUND_EXCEEDED);
        }
        // 退款单取原支付单的业务身份（平台 SPI A4，platform-spi #17）
        PayOrderRow payOrder = orders.findByPayNo(payNo);
        RefundOrderRow r = new RefundOrderRow();
        r.id = s.ids.nextId();
        r.refundNo = s.no("RF");
        r.payNo = payNo;
        r.txnNo = txnNo;
        r.bizType = bizType.name();
        r.bizNo = bizNo;
        r.bizCode = payOrder == null || payOrder.bizCode == null ? "" : payOrder.bizCode;
        r.amount = amount.amount();
        r.currency = amount.currency().getCurrencyCode();
        r.provider = t.provider;
        // 退款回到原收款连接（平台 SPI 计划 M5）：单据上的连接取原交易（渠道路由按 channel-payment 的绑定，这里是副本）
        r.connectionId = t.connectionId;
        r.reason = reason;
        r.splitNo = splits.forRefund(txnNo, orderNo, amount);
        r.createdAt = s.nowUtc();
        if (refunds.insertIgnoreOrder(r) == 0) {
            RefundOrderRow raced = refunds.findByBiz(bizType.name(), bizNo);
            warnIfDifferent(raced, txnNo, amount);
            return new Created(raced, null);
        }
        // 先建单后预留：退款单唯一键挡住并发重复请求，预留是对交易行的条件更新（可退余额不足或拒付暂停影响 0 行），
        // 抛错让调用方事务整体回滚，退款单不会孤立存在
        if (txns.reserveRefund(txnNo, amount.amount(), s.nowUtc()) == 0) {
            PayTransactionRow cur = txns.findByTxnNo(txnNo);
            throw new BizException(
                    Boolean.TRUE.equals(cur.refundHold)
                            ? PaymentError.PAY_REFUND_ON_HOLD
                            : PaymentError.PAY_REFUND_EXCEEDED);
        }
        RefundAttemptRow a = new RefundAttemptRow();
        a.id = s.ids.nextId();
        a.attemptNo = s.no("RA");
        a.refundNo = r.refundNo;
        a.seq = 1;
        a.createdAt = r.createdAt;
        refunds.insertAttempt(a);
        return new Created(refunds.findByRefundNo(r.refundNo), a.attemptNo);
    }

    /**
     * 人工重试（PaymentApi.retryRefund，售后“退款失败重试”）：FAILED 的退款单重新预留可退余额、新建尝试（seq + 1，记操作人），
     * 渠道请求由调用方在事务提交后发起；处理中或已成功返回 null（幂等）。
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public String reopen(String refundNo, long operatorId) {
        RefundOrderRow r = refunds.lockByRefundNo(refundNo);
        if (r == null) {
            throw new BizException(PaymentError.PAY_REFUND_NOT_FOUND);
        }
        if (!"FAILED".equals(r.status)) {
            return null;
        }
        if (txns.reserveRefund(r.txnNo, r.amount, s.nowUtc()) == 0) {
            PayTransactionRow cur = txns.findByTxnNo(r.txnNo);
            throw new BizException(
                    Boolean.TRUE.equals(cur.refundHold)
                            ? PaymentError.PAY_REFUND_ON_HOLD
                            : PaymentError.PAY_REFUND_EXCEEDED);
        }
        refunds.reopenOrder(refundNo, s.nowUtc());
        RefundAttemptRow last = refunds.latestAttempt(refundNo);
        RefundAttemptRow a = new RefundAttemptRow();
        a.id = s.ids.nextId();
        a.attemptNo = s.no("RA");
        a.refundNo = refundNo;
        a.seq = last == null ? 1 : last.seq + 1;
        a.operatorId = operatorId;
        a.createdAt = s.nowUtc();
        refunds.insertAttempt(a);
        return a.attemptNo;
    }

    /**
     * 同一业务幂等键（bizType, bizNo）再次请求但金额、币种或原交易不同（变更 iteration-5 #831）：仍返回原退款单（不改已有单据、
     * 不多退），但这说明调用方两次算出的退款不一样，实际退出去的是第一次的数——记 ERROR 与指标，由人工核对。
     */
    private static void warnIfDifferent(RefundOrderRow existing, String txnNo, Money amount) {
        if (existing == null) {
            return;
        }
        boolean same = existing.amount != null
                && existing.amount.compareTo(amount.amount()) == 0
                && amount.currency().getCurrencyCode().equals(existing.currency)
                && txnNo.equals(existing.txnNo);
        if (!same) {
            io.micrometer.core.instrument.Metrics.counter("shop.payment.refund.idempotent_mismatch")
                    .increment();
            log.error(
                    "refund {} requested again with different amount or transaction: biz={}/{} kept={} {} requested={} {}",
                    existing.refundNo,
                    existing.bizType,
                    existing.bizNo,
                    existing.amount,
                    existing.currency,
                    amount.amount(),
                    amount.currency().getCurrencyCode());
        }
    }

    /** 发起（或按同一 attemptNo 重发，渠道幂等）渠道退款；不在数据库事务中调用。渠道不可用时尝试保持处理中，由兜底任务重发。 */
    void submit(String attemptNo) {
        RefundAttemptRow a = refunds.findAttempt(attemptNo);
        if (a == null || !"PROCESSING".equals(a.status)) {
            return;
        }
        RefundOrderRow r = refunds.findByRefundNo(a.refundNo);
        if (resendWindowExpired(a.createdAt, s.nowUtc())) {
            // 渠道已不认原幂等键：不再自动发出，转人工到渠道后台核对（预留不释放；同类待办已处理过则重新打开）
            log.warn(
                    "refund {} attempt {} is older than {}, not resent automatically",
                    r.refundNo,
                    attemptNo,
                    RESEND_WINDOW);
            s.tx(st -> exceptions.open(r, attemptNo, Type.RETRY_EXHAUSTED, IDEMPOTENCY_WINDOW_EXPIRED));
            return;
        }
        PayTransactionRow t = txns.findByTxnNo(r.txnNo);
        ChannelRefundResult res;
        try {
            SplitPayments.RefundGate gate = r.splitNo == null ? null : splits.beforeRefund(r);
            if (gate != null && gate.waitFor() != null) {
                retryLater(a, r, gate.waitFor());
                return;
            }
            res = channels.refund(new ChannelRefundCommand(
                    r.provider,
                    attemptNo,
                    r.refundNo,
                    t.channelPaymentId,
                    PaymentMappings.money(r.amount, r.currency),
                    r.reason,
                    Map.of("refund_no", r.refundNo, "biz_type", r.bizType),
                    t.channelChargeId,
                    gate == null ? null : gate.key()));
        } catch (BizException e) {
            if (ChannelPaymentError.CHANNEL_PAYMENT_ALREADY_REFUNDED.code().equals(e.code())) {
                // 渠道说这笔已全额退款：钱已经出去了（本系统先前的尝试、或渠道后台人工退款），不能当失败释放可退额度再退一次。
                // 退款单与预留保持处理中，转人工到渠道后台核对后标记成功 / 失败
                s.tx(st -> exceptions.open(r, attemptNo, Type.CHANNEL_ALREADY_REFUNDED, e.code()));
                return;
            }
            if (TRANSIENT.contains(e.code())) {
                retryLater(a, r, e.code());
                return;
            }
            apply(attemptNo, null, RefundChannelStatus.FAILED, e.code());
            return;
        }
        apply(attemptNo, res.channelRefundId(), res.status(), res.channelFailCode());
    }

    /** 尝试建立已超过 {@link #RESEND_WINDOW}；建立时间未知按已过期处理（防重复退款，宁可转人工）。展示（退款异常列表）与执行共用。 */
    static boolean resendWindowExpired(LocalDateTime attemptCreatedAt, LocalDateTime now) {
        return attemptCreatedAt == null || !attemptCreatedAt.plus(RESEND_WINDOW).isAfter(now);
    }

    /** 渠道暂不可用：按指数退避安排下次重发（兜底任务按 next_retry_at 取）；超过上限转人工，预留不释放（请求可能已到达渠道）。 */
    private void retryLater(RefundAttemptRow a, RefundOrderRow r, String code) {
        int n = (a.retryCount == null ? 0 : a.retryCount) + 1;
        if (n > MAX_AUTO_RETRIES) {
            s.tx(st -> exceptions.open(r, a.attemptNo, Type.RETRY_EXHAUSTED, code));
            return;
        }
        LocalDateTime now = s.nowUtc();
        LocalDateTime next = now.plus(backoff(n));
        s.tx(st -> refunds.scheduleRetry(a.attemptNo, n, next, now));
        log.warn("refund {} attempt {} channel {} (retry {} at {})", r.refundNo, a.attemptNo, code, n, next);
    }

    /** 第 n 次重发前的等待：RETRY_BASE × 2^(n−1)，不超过 RETRY_CAP。 */
    static Duration backoff(int n) {
        Duration d = RETRY_BASE.multipliedBy(1L << Math.min(Math.max(n - 1, 0), 20));
        return d.compareTo(RETRY_CAP) > 0 ? RETRY_CAP : d;
    }

    /** 退款处理中超时：按渠道退款 ID 查询并推进。 */
    void query(String attemptNo) {
        RefundAttemptRow a = refunds.findAttempt(attemptNo);
        if (a == null || !"PROCESSING".equals(a.status) || a.channelRefundId == null) {
            return;
        }
        RefundOrderRow r = refunds.findByRefundNo(a.refundNo);
        ChannelRefundResult res = channels.queryRefund(r.provider, a.channelRefundId);
        apply(attemptNo, a.channelRefundId, res.status(), res.channelFailCode());
    }

    /** 推进退款尝试与退款单（同步返回、webhook、查询共用；终态条件更新保证只处理一次）。 */
    void apply(String attemptNo, String channelRefundId, RefundChannelStatus status, String failCode) {
        s.tx(st -> {
            RefundAttemptRow a0 = refunds.findAttempt(attemptNo);
            if (a0 == null) {
                return null;
            }
            RefundOrderRow r = refunds.lockByRefundNo(a0.refundNo);
            // 加锁后重读尝试：并发的成功推进已在锁内提交时，失败分支须按最新状态判定“成功后转失败”（READ COMMITTED 下能读到）
            RefundAttemptRow a = refunds.findAttempt(attemptNo);
            if (channelRefundId != null) {
                refunds.bindAttemptChannelRefund(attemptNo, channelRefundId, s.nowUtc());
                refunds.bindOrderChannelRefund(r.refundNo, channelRefundId, s.nowUtc());
            }
            Money amount = PaymentMappings.money(r.amount, r.currency);
            switch (status) {
                case SUCCEEDED -> applySucceeded(a, r, attemptNo, channelRefundId, amount);
                case FAILED, CANCELED -> applyFailed(a, r, attemptNo, failCode, amount);
                case PENDING -> {
                    // 等 webhook 或兜底查询
                }
            }
            return null;
        });
    }

    /** 退款成功（在 apply 的事务内、退款单已锁）：尝试终态条件更新只生效一次，退款单记成功、交易确认已退、支付单累加已退，写 REFUND 流水并发 RefundSucceeded。 */
    private void applySucceeded(
            RefundAttemptRow a, RefundOrderRow r, String attemptNo, String channelRefundId, Money amount) {
        if (refunds.finishAttempt(attemptNo, "SUCCEEDED", null, false, s.nowUtc()) == 0) {
            return;
        }
        refunds.finishOrder(r.refundNo, "SUCCEEDED", null, s.nowUtc());
        exceptions.autoResolve(r.refundNo);
        if (txns.confirmRefund(r.txnNo, r.amount, s.nowUtc()) == 0) {
            // 预留不在了（不变量被破坏）：钱已从渠道退出，这里不能回滚——否则渠道结果反复处理失败；交易的已退金额没有累加，
            // 可退余额虚高，必须人工核对（全局 review 2026-12-19 C-09）
            log.error(
                    "refund {} succeeded but the reservation on txn {} was gone: refunded amount not recorded, check"
                            + " manually",
                    r.refundNo,
                    r.txnNo);
        }
        // 支付单只在该交易是它的已付交易时累加（关单后到账、重复支付的自动退款不是），0 行是预期，不检查
        orders.addRefunded(r.payNo, r.txnNo, r.amount, s.nowUtc());
        PayOrderRow o = orders.findByPayNo(r.payNo);
        if (r.splitNo != null) {
            splits.refunded(r, o);
        }
        String ref = channelRefundId != null ? channelRefundId : a.channelRefundId;
        s.recordFlow(
                "REFUND",
                -1,
                amount,
                r.provider,
                ref != null ? ref : r.refundNo,
                null,
                r.payNo,
                o.parentOrderNo,
                r.refundNo,
                "REFUND",
                r.refundNo,
                o.bizCode);
        s.publisher.publishEvent(new RefundSucceeded(
                DomainEvent.newEventId(),
                r.bizNo,
                s.now(),
                r.refundNo,
                r.bizType,
                r.payNo,
                o.parentOrderNo,
                r.txnNo,
                amount,
                "ONLINE",
                s.now(),
                o.bizCode));
    }

    /** 退款失败 / 取消（在 apply 的事务内、退款单已锁）：尝试终态条件更新只生效一次（已成功的转失败登记异常待办），退款单记失败、释放预留并发 RefundFailed。 */
    private void applyFailed(RefundAttemptRow a, RefundOrderRow r, String attemptNo, String failCode, Money amount) {
        boolean permanent = failCode != null && PERMANENT.contains(failCode);
        if (refunds.finishAttempt(attemptNo, "FAILED", failCode, permanent, s.nowUtc()) == 0) {
            if ("SUCCEEDED".equals(a.status)) {
                // Stripe 退款可能在 succeeded 之后转为 failed（款未退到买家）：本地已记成功、已发 RefundSucceeded、账本已记退款。
                // 自动冲回需要财务口径（账本冲销、交易退款状态、是否重新退款），一期不自动处理：登记退款异常待办（后台可见、告警），
                // 财务线下处理后标记（变更 iteration-4 #183）
                exceptions.open(r, attemptNo, Type.FAILED_AFTER_SUCCEEDED, failCode);
            }
            return;
        }
        refunds.finishOrder(r.refundNo, "FAILED", failCode, s.nowUtc());
        exceptions.autoResolve(r.refundNo);
        if (txns.releaseRefund(r.txnNo, r.amount, s.nowUtc()) == 0) {
            // 预留已不在，没有可释放的：偏保守（不会多退），记录以便核对
            log.error("refund {} failed but the reservation on txn {} was already gone", r.refundNo, r.txnNo);
        }
        PayOrderRow o = orders.findByPayNo(r.payNo);
        log.error("refund {} failed: code={} permanent={}", r.refundNo, failCode, permanent);
        s.publisher.publishEvent(new RefundFailed(
                DomainEvent.newEventId(),
                r.bizNo,
                s.now(),
                r.refundNo,
                r.bizType,
                r.payNo,
                o.parentOrderNo,
                amount,
                failCode,
                permanent,
                o.bizCode));
    }
}
