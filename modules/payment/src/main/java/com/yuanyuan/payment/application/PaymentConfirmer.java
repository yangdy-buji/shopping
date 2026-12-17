package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelConfirmCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.payment.api.FailReason;
import com.yuanyuan.payment.api.PaymentApi.ConfirmPaymentCommand;
import com.yuanyuan.payment.api.PaymentApi.FrontAction;
import com.yuanyuan.payment.api.PaymentApi.PaymentConfirmView;
import com.yuanyuan.payment.api.PaymentError;
import com.yuanyuan.payment.api.TxnStatus;
import com.yuanyuan.payment.domain.PaymentMappings;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 收银台的服务端确认（confirmPayment）：核对风控票据后向渠道确认扣款，并按渠道结果推进尝试。调用链见 {@link CheckoutPaymentService}。 */
@Component
class PaymentConfirmer {

    private static final Duration CONFIRM_GRACE = Duration.ofMinutes(1);

    private final PaySupport s;
    private final PayTransactionMapper txns;
    private final ChannelPaymentApi channels;
    private final PaymentResultProcessor results;
    private final PayTokens tokens;
    private final PaymentAttempts attempts;

    PaymentConfirmer(
            PaySupport s,
            PayTransactionMapper txns,
            ChannelPaymentApi channels,
            PaymentResultProcessor results,
            PayTokens tokens,
            PaymentAttempts attempts) {
        this.s = s;
        this.txns = txns;
        this.channels = channels;
        this.results = results;
        this.tokens = tokens;
        this.attempts = attempts;
    }

    /**
     * 确认支付：校验归属、截止时间（含宽限）、风控票据与 PayPal 订单号；同一尝试同一确认令牌重复提交时返回当前状态（幂等）。
     * 风控 BLOCK 记失败，ALLOW 以外要求人机验证；熔断打开时不写“已提交”，买家可直接重试。
     *
     * 标记“已提交”后调渠道确认：确定没发出的撤回提交；可能已到达渠道的保持处理中，由兜底查询推进。成功时按渠道状态刷新，
     * 3DS 等需要买家动作的返回前端动作，最终结果以 webhook 为准。
     */
    PaymentConfirmView confirm(ConfirmPaymentCommand cmd) {
        PayOrderRow order = attempts.ownedOrder(cmd.payNo(), cmd.userId());
        PayTransactionRow t = attempts.txnOf(order, cmd.txnNo());
        checkConfirmable(order, t, cmd);
        // 已保存的卡没有确认令牌：幂等键用保存记录 ID（同一尝试只能用创建时绑定的那张卡）
        boolean saved = t.savedMethodId != null
                && (cmd.confirmationToken() == null || cmd.confirmationToken().isBlank());
        String tokenHash = saved
                ? Hashes.sha256Hex("saved:" + t.savedMethodId)
                : cmd.confirmationToken() == null ? null : Hashes.sha256Hex(cmd.confirmationToken());
        if (tokenHash == null) {
            throw new BizException(PaymentError.PAY_TOKEN_INVALID);
        }
        // 幂等：同一 txnNo + confirmationToken 已提交过，返回当前状态
        if (tokenHash.equals(t.confirmTokenHash) && !Set.of("CREATED", "FAILED").contains(t.status)) {
            return view(order, txns.findByTxnNo(t.txnNo));
        }
        if ("SUCCEEDED".equals(t.status)) {
            return view(order, t);
        }
        switch (cmd.riskTicket().decision()) {
            case "BLOCK" -> {
                results.riskBlock(t.txnNo);
                return view(order, txns.findByTxnNo(t.txnNo));
            }
            case "ALLOW" -> {
                // 继续
            }
            default -> throw new BizException(PaymentError.PAY_CAPTCHA_REQUIRED);
        }
        markSubmitted(t, tokenHash, cmd);
        ChannelPaymentResult res;
        try {
            res = channels.confirmPayment(new ChannelConfirmCommand(
                    t.provider, t.txnNo, t.channelPaymentId, saved ? null : cmd.confirmationToken()));
        } catch (BizException e) {
            return onConfirmError(order, t, tokenHash, e);
        }
        return applyConfirmResult(order, t, tokenHash, res);
    }

    /** 校验截止时间（含宽限）、风控票据，PayPal 尝试的确认令牌须等于已绑定的渠道订单号。 */
    private void checkConfirmable(PayOrderRow order, PayTransactionRow t, ConfirmPaymentCommand cmd) {
        Instant now = s.now();
        if (now.isAfter(PaymentMappings.instant(order.expireAt).plus(CONFIRM_GRACE))) {
            throw new BizException(PaymentError.PAY_DEADLINE_EXCEEDED);
        }
        tokens.verifyRisk(cmd.riskTicket(), order.parentOrderNo, t.txnNo, t.cardFingerprint, now);
        if (CheckoutPaymentService.PAYPAL.equals(t.provider)
                && (t.channelPaymentId == null || !t.channelPaymentId.equals(cmd.confirmationToken()))) {
            throw new BizException(PaymentError.PAY_WALLET_ORDER_INVALID);
        }
    }

    /** 渠道熔断打开时直接拒绝；否则条件更新标记“已提交确认”，影响 0 行（并发提交）报处理中。 */
    private void markSubmitted(PayTransactionRow t, String tokenHash, ConfirmPaymentCommand cmd) {
        // 熔断打开时确定发不出去：不写“已提交”，尝试保持原状，买家稍后可以直接重试（否则要等兜底查询把它推进，变更 iteration-5 #450）
        if (!channels.isAccepting(t.provider)) {
            throw new BizException(PaymentError.PAY_CHANNEL_UNAVAILABLE);
        }
        int n = s.tx(st -> txns.markConfirmSubmitted(t.txnNo, tokenHash, cmd.clientIp(), cmd.sessionId(), s.nowUtc()));
        if (n == 0) {
            throw new BizException(PaymentError.PAY_IN_PROGRESS);
        }
    }

    /** 渠道确认出错：状态冲突时按渠道刷新并返回当前状态；令牌无效记失败；确定没发出的撤回提交；其余保持处理中并抛渠道错误。 */
    private PaymentConfirmView onConfirmError(
            PayOrderRow order, PayTransactionRow t, String tokenHash, BizException e) {
        if (ChannelPaymentError.CHANNEL_PAYMENT_STATE.code().equals(e.code())) {
            attempts.refresh(txns.findByTxnNo(t.txnNo));
            return view(order, txns.findByTxnNo(t.txnNo));
        }
        if (ChannelPaymentError.CHANNEL_PAYMENT_TOKEN_INVALID.code().equals(e.code())) {
            results.fail(t.txnNo, FailReason.UNKNOWN, e.code());
        }
        // 熔断挡下（半开名额已满、或检查之后才打开）：确定没发出，撤回提交，买家可以直接重试（变更 iteration-5 #451）
        if (ChannelPaymentError.notSent(e)) {
            s.tx(st -> txns.revertConfirmSubmitted(t.txnNo, tokenHash, s.nowUtc()));
            throw PaymentAttempts.channelError(e);
        }
        // 渠道不可用：请求可能已到达渠道，尝试保持处理中，由兜底查询（PendingTxnQueryJob）推进
        throw PaymentAttempts.channelError(e);
    }

    /**
     * 按渠道确认结果推进尝试并返回当前状态；需要买家动作（3DS）时带上前端动作。
     * 换卡重付复用同一条尝试，上一张卡的失败事件可能在本次提交途中才到、先把尝试置为 FAILED：以本次的同步结果为准（变更 iteration-5 #1021）。
     */
    private PaymentConfirmView applyConfirmResult(
            PayOrderRow order, PayTransactionRow t, String tokenHash, ChannelPaymentResult res) {
        attempts.recordConnection(t.txnNo, res.connectionId());
        switch (res.status()) {
            case SUCCEEDED -> attempts.refresh(txns.findByTxnNo(t.txnNo));
            case FAILED, REQUIRES_PAYMENT_METHOD -> {
                FailReason reason = PaymentMappings.toFailReason(res.failReason());
                if (results.fail(t.txnNo, reason, res.channelFailCode()) == PaymentResultProcessor.Outcome.IGNORED) {
                    s.tx(st ->
                            txns.replaceFailure(t.txnNo, tokenHash, reason.name(), res.channelFailCode(), s.nowUtc()));
                }
            }
            case CANCELED -> results.cancel(t.txnNo);
            // 3DS 进行中或异步到账：保持 PROCESSING，结果以 webhook 为准
            case REQUIRES_ACTION, PROCESSING -> s.tx(st -> txns.resumeProcessing(t.txnNo, tokenHash, s.nowUtc()));
        }
        PaymentConfirmView v = view(order, txns.findByTxnNo(t.txnNo));
        if (res.status() == com.yuanyuan.channel.payment.api.ChannelStatus.REQUIRES_ACTION
                && res.frontAction() != null
                && res.frontAction().value() != null) {
            return new PaymentConfirmView(
                    v.payNo(),
                    v.txnNo(),
                    v.status(),
                    new FrontAction(
                            PaymentAttempts.actionType(res.frontAction()),
                            res.frontAction().value()),
                    null,
                    null);
        }
        return v;
    }

    private PaymentConfirmView view(PayOrderRow order, PayTransactionRow t) {
        TxnStatus st = TxnStatus.valueOf(t.status);
        FailReason r = st == TxnStatus.FAILED ? PaymentMappings.failReason(t.failCode) : null;
        return new PaymentConfirmView(order.payNo, t.txnNo, st, null, r, PaymentMappings.buyerMessage(r));
    }
}
