package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.PaymentMethodPreview;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.payment.api.PaymentApi.CreateWalletOrderCommand;
import com.yuanyuan.payment.api.PaymentApi.PaymentMethodPreviewView;
import com.yuanyuan.payment.api.PaymentApi.PreparePaymentMethodCommand;
import com.yuanyuan.payment.api.PaymentApi.WalletOrderStartView;
import com.yuanyuan.payment.api.PaymentError;
import com.yuanyuan.payment.api.PaymentMethodType;
import com.yuanyuan.payment.domain.PaymentMappings;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PayRedis;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 收银台的支付方式准备（preparePaymentMethod）：读出支付方式身份、品牌与尾号写到尝试上，并做人机验证与指纹频控；另有 PayPal 落单前建渠道订单。
 * 调用链见 {@link CheckoutPaymentService}。
 */
@Component
class PaymentMethodPreparer {

    private static final Logger log = LoggerFactory.getLogger(PaymentMethodPreparer.class);

    private final PaySupport s;
    private final PayTransactionMapper txns;
    private final ChannelPaymentApi channels;
    private final PaymentResultProcessor results;
    private final PayTokens tokens;
    private final PayRedis redis;
    private final SavedMethodService savedMethods;
    private final ChannelRouter router;
    private final PaymentAttempts attempts;

    PaymentMethodPreparer(
            PaySupport s,
            PayTransactionMapper txns,
            ChannelPaymentApi channels,
            PaymentResultProcessor results,
            PayTokens tokens,
            PayRedis redis,
            SavedMethodService savedMethods,
            ChannelRouter router,
            PaymentAttempts attempts) {
        this.s = s;
        this.txns = txns;
        this.channels = channels;
        this.results = results;
        this.tokens = tokens;
        this.redis = redis;
        this.savedMethods = savedMethods;
        this.router = router;
        this.attempts = attempts;
    }

    PaymentMethodPreviewView prepare(PreparePaymentMethodCommand cmd) {
        PayOrderRow order = attempts.ownedOrder(cmd.payNo(), cmd.userId());
        PayTransactionRow t = attempts.txnOf(order, cmd.txnNo());
        if ("PROCESSING".equals(t.status)) {
            throw new BizException(PaymentError.PAY_IN_PROGRESS);
        }
        boolean paypal = CheckoutPaymentService.PAYPAL.equals(t.provider);
        if (paypal ? !"CREATED".equals(t.status) : !PaymentAttempts.reusable(t, t.amount)) {
            throw new BizException(paypal ? PaymentError.PAY_WALLET_ORDER_INVALID : PaymentError.PAY_TOKEN_INVALID);
        }
        List<PayRedis.Dim> dims = List.of(
                new PayRedis.Dim("SESSION", cmd.sessionId()),
                new PayRedis.Dim("USER", String.valueOf(cmd.userId())),
                new PayRedis.Dim("IP", cmd.clientIp()));
        PayRedis.Level level = redis.level(dims);
        if (level == PayRedis.Level.BLOCK) {
            throw new BizException(PaymentError.PAY_CAPTCHA_REQUIRED);
        }
        // 人机验证令牌的校验在用户模块（RiskApi.verifyChallenge），支付不能调用，只判带了令牌（变更 #65）；交易只转交校验过的令牌（iteration-5 #848）
        if (level == PayRedis.Level.CHALLENGE
                && (cmd.captchaToken() == null || cmd.captchaToken().isBlank())) {
            return new PaymentMethodPreviewView(t.txnNo, null, null, null, true);
        }
        if (t.savedMethodId != null) {
            return prepareSaved(order, t);
        }
        if (paypal) {
            return preparePayPal(order, t, cmd.confirmationToken());
        }
        PaymentMethodPreview p;
        try {
            p = channels.inspectPaymentMethod(t.provider, cmd.confirmationToken());
        } catch (BizException e) {
            throw PaymentAttempts.channelError(e);
        }
        String fp = p.fingerprint() != null ? p.fingerprint() : p.channelPaymentMethodId();
        if (fp == null) {
            throw new BizException(PaymentError.PAY_TOKEN_INVALID);
        }
        String identity = tokens.identity(fp);
        if (redis.level(List.of(new PayRedis.Dim("FINGERPRINT", identity))) == PayRedis.Level.BLOCK) {
            throw new BizException(PaymentError.PAY_CAPTCHA_REQUIRED);
        }
        String last4 = p.last4() != null && p.last4().length() > 4
                ? p.last4().substring(p.last4().length() - 4)
                : p.last4();
        String brand = p.brand() != null && p.brand().length() > 16 ? p.brand().substring(0, 16) : p.brand();
        s.tx(st -> txns.updatePaymentMethod(
                t.txnNo, PaymentMappings.fromChannel(p.method()).name(), identity, brand, last4, s.nowUtc()));
        return new PaymentMethodPreviewView(t.txnNo, identity, brand, last4, false);
    }

    /** 已保存的卡：不 inspect 确认令牌，支付方式身份与品牌尾号取自保存记录（保存时已按同一 HMAC 计算）。 */
    private PaymentMethodPreviewView prepareSaved(PayOrderRow order, PayTransactionRow t) {
        SavedMethodService.Setup saved = savedMethods.setupFor(t.provider, order.userId, t.savedMethodId, false);
        if (saved.identity() == null) {
            throw new BizException(PaymentError.PAY_METHOD_NOT_FOUND);
        }
        if (redis.level(List.of(new PayRedis.Dim("FINGERPRINT", saved.identity()))) == PayRedis.Level.BLOCK) {
            throw new BizException(PaymentError.PAY_CAPTCHA_REQUIRED);
        }
        s.tx(st -> txns.updatePaymentMethod(
                t.txnNo, saved.method(), saved.identity(), saved.brand(), saved.last4(), s.nowUtc()));
        return new PaymentMethodPreviewView(t.txnNo, saved.identity(), saved.brand(), saved.last4(), false);
    }

    /**
     * PayPal：确认令牌 = PayPal 订单号。核对渠道订单已批准、属于该付款方（custom_id）、金额与币种等于本尝试，并且未被其他尝试使用，
     * 然后绑定到尝试、写入支付方式身份（HMAC("pmid:paypal:" + payer id)）。不扣款。
     */
    private PaymentMethodPreviewView preparePayPal(PayOrderRow order, PayTransactionRow t, String channelOrderId) {
        if (channelOrderId == null || channelOrderId.isBlank()) {
            throw new BizException(PaymentError.PAY_WALLET_ORDER_INVALID);
        }
        if (t.channelPaymentId != null && !t.channelPaymentId.equals(channelOrderId)) {
            throw new BizException(PaymentError.PAY_WALLET_ORDER_INVALID);
        }
        PayTransactionRow other = txns.findByChannelPayment(t.provider, channelOrderId);
        if (other != null && !other.txnNo.equals(t.txnNo)) {
            throw new BizException(PaymentError.PAY_WALLET_ORDER_INVALID);
        }
        ChannelPaymentApi.WalletOrderView w;
        try {
            w = channels.queryWalletOrder(t.provider, channelOrderId);
        } catch (BizException e) {
            if (ChannelPaymentError.CHANNEL_PAYMENT_TOKEN_INVALID.code().equals(e.code())) {
                throw new BizException(PaymentError.PAY_WALLET_ORDER_INVALID);
            }
            throw PaymentAttempts.channelError(e);
        }
        if (!w.approved()
                || w.payer() == null
                || w.payer().fingerprint() == null
                || !tokens.walletBinding(order.payerType, order.userId).equals(w.payerBinding())) {
            log.warn(
                    "paypal order rejected for txn {}: approved={} bound={}",
                    t.txnNo,
                    w.approved(),
                    w.payerBinding() != null);
            throw new BizException(PaymentError.PAY_WALLET_ORDER_INVALID);
        }
        Money expected = PaymentMappings.money(t.amount, t.currency);
        if (w.amount() == null || w.amount().compareTo(expected) != 0) {
            // 价格在批准后变化：不扣款，本尝试作废，买家按新金额重新批准（设计“金额不一致时不 capture”）
            log.warn(
                    "paypal order amount mismatch for txn {}: expected={} approved={}",
                    t.txnNo,
                    expected.toPlainString(),
                    w.amount() == null ? null : w.amount().toPlainString());
            results.cancel(t.txnNo);
            throw new BizException(PaymentError.PAY_AMOUNT_MISMATCH);
        }
        int n;
        try {
            n = s.tx(st -> txns.bindWalletOrder(t.txnNo, channelOrderId, s.nowUtc()));
        } catch (org.springframework.dao.DuplicateKeyException e) {
            n = 0;
        }
        if (n == 0) {
            throw new BizException(PaymentError.PAY_WALLET_ORDER_INVALID);
        }
        String identity = tokens.identity(w.payer().fingerprint());
        if (redis.level(List.of(new PayRedis.Dim("FINGERPRINT", identity))) == PayRedis.Level.BLOCK) {
            throw new BizException(PaymentError.PAY_CAPTCHA_REQUIRED);
        }
        s.tx(st -> txns.updatePaymentMethod(
                t.txnNo, PaymentMethodType.PAYPAL.name(), identity, "paypal", null, s.nowUtc()));
        return new PaymentMethodPreviewView(t.txnNo, identity, "paypal", null, false);
    }

    /** PayPal 落单前建渠道订单（PaymentApi.createWalletOrder）。幂等键 = requestId 的哈希（PayPal-Request-Id 长度有限）。 */
    WalletOrderStartView createWalletOrder(CreateWalletOrderCommand cmd) {
        if (cmd.method() != PaymentMethodType.PAYPAL
                || cmd.amount() == null
                || !cmd.amount().isPositive()
                || cmd.requestId() == null
                || cmd.requestId().isBlank()) {
            throw new BizException(PaymentError.PAY_CAPABILITY_UNSUPPORTED);
        }
        String provider = router.route(cmd.method(), cmd.amount(), cmd.userId());
        ChannelPaymentApi.WalletOrderView w;
        try {
            w = channels.createWalletOrder(new ChannelPaymentApi.WalletOrderCommand(
                    provider,
                    "wo-" + Hashes.sha256Hex(cmd.requestId()).substring(0, 40),
                    cmd.amount(),
                    tokens.walletBinding("BUYER", cmd.userId()),
                    null,
                    cmd.returnUrl(),
                    cmd.cancelUrl()));
        } catch (BizException e) {
            throw PaymentAttempts.channelError(e);
        }
        return new WalletOrderStartView(provider, w.channelOrderId(), w.approveUrl(), w.amount());
    }
}
