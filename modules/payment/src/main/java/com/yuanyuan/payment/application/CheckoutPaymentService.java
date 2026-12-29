package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.CaptureMode;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelCreatePaymentCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentQueryResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentResult;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.CardMinimum;
import com.yuanyuan.common.paytoken.PayableToken;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.PaymentApi.FrontAction;
import com.yuanyuan.payment.api.PaymentApi.PaymentStartView;
import com.yuanyuan.payment.api.PaymentApi.SettleZeroCommand;
import com.yuanyuan.payment.api.PaymentApi.StartPaymentCommand;
import com.yuanyuan.payment.api.PaymentError;
import com.yuanyuan.payment.api.PaymentMethodType;
import com.yuanyuan.payment.api.TxnStatus;
import com.yuanyuan.payment.domain.PaymentMappings;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PayRedis;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 收银台（支付“发起支付”“二次支付”“服务端确认流程”）：startPayment → preparePaymentMethod → （交易 checkPaymentRisk）→ confirmPayment。
 * 渠道调用一律在数据库事务之外；同一 pay_no 的建尝试用 Redis 锁防多端并发。渠道由 {@link ChannelRouter} 按支付方式选出（迭代 5 切片 5E）：
 * 卡与钱包 → stripe；PAYPAL → paypal。本类只管发起支付与零元单；准备在 {@link PaymentMethodPreparer}，确认在 {@link PaymentConfirmer}。
 *
 * <p>PayPal（支付“PayPal 渠道”支付时序，变更 iteration-5 #102）：渠道订单在落单前由 {@link PaymentMethodPreparer#createWalletOrder} 建好、买家已在 PayPal 批准；
 * start 只建本地尝试（不调渠道）；prepare 以确认令牌 = PayPal 订单号核对“已批准、金额等于应付、custom_id 属于该买家、未被其他尝试使用”后绑定，
 * 支付方式身份取 payer id；confirm 即 capture（PayPal-Request-Id = txnNo）。金额不一致不扣款（PAY_AMOUNT_MISMATCH），须按新金额重新批准。
 */
@Component
class CheckoutPaymentService {

    private static final Logger log = LoggerFactory.getLogger(CheckoutPaymentService.class);
    static final String STRIPE = "stripe";
    static final String PAYPAL = "paypal";
    /**
     * 微信支付（中国站 C3-1b、C3-1c，cn-#30、#31）：start 即建单并下发前端动作（JSAPI 参数包或扫码 code_url），没有服务端确认，
     * 结果以回调与查单为准。
     */
    static final String WECHATPAY = "wechatpay";
    /** 微信支付平台收付通（平台入驻订单，iteration-5 #1071）：前端动作与直连商户相同。 */
    static final String WECHATPAY_ECOMMERCE = "wechatpay-ecommerce";
    /** 微信 prepay_id / code_url 有效期 2 小时：复用同额尝试只在此时长内（留 10 分钟余量）。 */
    static final Duration WECHAT_PREPAY_REUSE = Duration.ofMinutes(110);

    static final String CLIENT_MINIPROGRAM = "miniprogram";
    /** 手机微信内置浏览器（公众号 JSAPI，cn-#68），web-buyer PaymentClient.WECHAT_H5。 */
    static final String CLIENT_WECHAT_H5 = "wechat-h5";
    /** 支付宝（中国站 C3-2，cn-#32）：电脑 / 手机网站支付，前端动作是跳转地址。 */
    static final String ALIPAY = "alipay";
    /** 整页跳转的前端动作（支付宝、微信 H5 支付）：地址不留存、不复用。 */
    static final String REDIRECT_URL = "REDIRECT_URL";
    /** 内部“无需支付”没有付款人 openid 与发起端（带 bizCode 的 api record 主代码不以字面量 null 收尾，BizCodeConstructorGuardTest）。 */
    static final String NO_PAYER_OPENID = null;

    static final String NO_CLIENT_TYPE = null;
    static final String NO_GOODS_DESCRIPTION = null;
    /** 内部“无需支付”（零元单，变更 iteration-5 #781）：没有渠道，不调用 ChannelPaymentApi，不参与路由、对账与退款。 */
    static final String INTERNAL = "internal";

    /**
     * pay_no 锁的缺省时长（变更 iteration-5 #840）：锁内可能连调四五次渠道（刷新、取消旧尝试、建单），单次最坏约 24 秒（Stripe 读超时 10 秒、
     * 重试 1 次），原来的 30 秒会在锁内过期。锁只用来减少并发调渠道；关单与重复发起的正确性靠新建与绑定尝试时的支付单行锁复查。
     */
    static final Duration DEFAULT_LOCK_TTL = Duration.ofMinutes(2);

    /** 3DS 停在 requires_action 超过多久（自确认提交起）视为买家放弃，再次发起支付时可取消并换卡重付。 */
    static final Duration STALE_ACTION = Duration.ofMinutes(5);
    /** 确认请求可能仍在途的时长（渠道读超时 10 秒加余量）：其间渠道仍显示 requires_payment_method，不能据此取消。 */
    static final Duration CONFIRM_IN_FLIGHT = Duration.ofSeconds(30);

    private final PaySupport s;
    private final PayOrderMapper orders;
    private final PayTransactionMapper txns;
    private final ChannelPaymentApi channels;
    private final PaymentResultProcessor results;
    private final PayTokens tokens;
    private final PayRedis redis;
    private final SavedMethodService savedMethods;
    private final ChannelRouter router;
    private final PaymentAttempts attempts;
    private final Duration lockTtl;
    private final SplitPayments splits;

    CheckoutPaymentService(
            PaySupport s,
            PayOrderMapper orders,
            PayTransactionMapper txns,
            ChannelPaymentApi channels,
            PaymentResultProcessor results,
            PayTokens tokens,
            PayRedis redis,
            SavedMethodService savedMethods,
            ChannelRouter router,
            PaymentAttempts attempts,
            SplitPayments splits) {
        this(
                s,
                orders,
                txns,
                channels,
                results,
                tokens,
                redis,
                savedMethods,
                router,
                attempts,
                splits,
                DEFAULT_LOCK_TTL);
    }

    @org.springframework.beans.factory.annotation.Autowired
    CheckoutPaymentService(
            PaySupport s,
            PayOrderMapper orders,
            PayTransactionMapper txns,
            ChannelPaymentApi channels,
            PaymentResultProcessor results,
            PayTokens tokens,
            PayRedis redis,
            SavedMethodService savedMethods,
            ChannelRouter router,
            PaymentAttempts attempts,
            SplitPayments splits,
            @org.springframework.beans.factory.annotation.Value("${shop.payment.start-lock-ttl:PT2M}")
                    Duration lockTtl) {
        this.lockTtl = lockTtl == null || lockTtl.isZero() || lockTtl.isNegative() ? DEFAULT_LOCK_TTL : lockTtl;
        this.router = router;
        this.splits = splits;
        this.attempts = attempts;
        this.s = s;
        this.orders = orders;
        this.txns = txns;
        this.channels = channels;
        this.results = results;
        this.tokens = tokens;
        this.redis = redis;
        this.savedMethods = savedMethods;
    }

    PaymentStartView start(StartPaymentCommand cmd) {
        return start(cmd, List.of());
    }

    /** @param shares 平台入驻订单的各子单；其他订单为空 */
    PaymentStartView start(StartPaymentCommand cmd, List<PaymentApi.SellerShare> shares) {
        PayableToken token = cmd.payableToken();
        tokens.verifyPayable(token, s.now());
        // 应付为 0 不走渠道（Stripe 不能建 0 元 PaymentIntent）：交易应改走 settleWithoutCharge（变更 iteration-5 #781）
        if (token.amount() == null || !token.amount().isPositive()) {
            throw new BizException(PaymentError.PAY_ZERO_AMOUNT_NO_CHANNEL);
        }
        PaymentMethodType method = cmd.method() == null ? PaymentMethodType.CARD : cmd.method();
        if (!EnumSet.of(
                        PaymentMethodType.CARD,
                        PaymentMethodType.APPLE_PAY,
                        PaymentMethodType.GOOGLE_PAY,
                        PaymentMethodType.PAYPAL,
                        PaymentMethodType.WECHAT_PAY,
                        PaymentMethodType.ALIPAY)
                .contains(method)) {
            throw new BizException(PaymentError.PAY_CAPABILITY_UNSUPPORTED);
        }
        boolean wallet = method == PaymentMethodType.PAYPAL
                || method == PaymentMethodType.WECHAT_PAY
                || method == PaymentMethodType.ALIPAY;
        // 按发起端的可用性与收银台列表共用 PaymentMethodType.availableOn（各发起端允许的方式见该方法）
        // 手机浏览器的微信支付要看渠道有没有开通 H5 支付，路由出渠道后再判定（cn-#87）
        boolean wechatH5 = method.needsWechatH5(cmd.clientType());
        if (!wechatH5 && !method.availableOn(cmd.clientType())) {
            throw new BizException(PaymentError.PAY_CAPABILITY_UNSUPPORTED);
        }
        // 小程序与手机微信内置浏览器只能用 JSAPI 调起（wx.requestPayment / WeixinJSBridge），须有付款人 openid；电脑网页没有时走扫码
        // （cn-#31、cn-#68）
        if (method == PaymentMethodType.WECHAT_PAY
                && (CLIENT_MINIPROGRAM.equals(cmd.clientType()) || CLIENT_WECHAT_H5.equals(cmd.clientType()))
                && (cmd.payerOpenId() == null || cmd.payerOpenId().isBlank())) {
            throw new BizException(PaymentError.PAY_WECHAT_PAYER_REQUIRED);
        }
        if (wallet && (cmd.savedMethodId() != null || cmd.savePaymentMethod())) {
            // PayPal Vault 一期不做（二期按 SavedPaymentCapability 接入）
            throw new BizException(PaymentError.PAY_CAPABILITY_UNSUPPORTED);
        }
        // 银行卡最低扣款 $0.50（变更 iteration-5 #782）：应付 $0.01–$0.49 的卡类不调 Stripe（会被渠道拒绝），提示改用 PayPal；
        // 先于路由判定，路由表若未配置下限也不会落到渠道
        if (EnumSet.of(PaymentMethodType.CARD, PaymentMethodType.APPLE_PAY, PaymentMethodType.GOOGLE_PAY)
                        .contains(method)
                && CardMinimum.below(token.amount())) {
            throw new BizException(PaymentError.PAY_AMOUNT_BELOW_CARD_MINIMUM);
        }
        String provider = shares.isEmpty()
                ? router.route(method, token.amount(), token.payerId())
                : router.route(method, token.amount(), token.payerId(), true);
        List<PaymentApi.SellerShare> split = !shares.isEmpty() && splits.supported(provider) ? shares : List.of();
        splits.requireAccounts(provider, split);
        if (wechatH5 && !method.availableOn(cmd.clientType(), channels.clientConfig(provider))) {
            throw new BizException(PaymentError.PAY_CAPABILITY_UNSUPPORTED);
        }
        PayOrderRow order = ensureOrder(token, cmd.bizCode());
        // 已保存的支付方式（切片 P A28）：校验归属、确保渠道 Customer（事务外）；只对买家付款、Stripe 开放
        SavedMethodService.Setup setup = "BUYER".equals(order.payerType) && STRIPE.equals(provider)
                ? savedMethods.setupFor(provider, order.userId, cmd.savedMethodId(), cmd.savePaymentMethod())
                : SavedMethodService.Setup.NONE;
        String lock = redis.tryLock(order.payNo, lockTtl);
        if (lock == null) {
            throw new BizException(PaymentError.PAY_IN_PROGRESS);
        }
        try {
            return startLocked(order.payNo, method, provider, cmd, setup, split);
        } finally {
            redis.unlock(order.payNo, lock);
        }
    }

    /**
     * 应付为 0：不调渠道。令牌金额须恰好为 0；已支付返回当前视图（双击、重放幂等）；pay_no 锁内复用未终结的内部尝试或新建一笔
     * （provider = internal、method = NONE），经 {@link PaymentResultProcessor#succeed} 推进（只发一次 PaySucceeded，零额不写 COLLECT 流水）。
     */
    PaymentStartView settleWithoutCharge(SettleZeroCommand cmd) {
        PayableToken token = cmd.payableToken();
        tokens.verifyPayable(token, s.now());
        if (token.amount() == null || !token.amount().isZero()) {
            throw new BizException(PaymentError.PAY_CAPABILITY_UNSUPPORTED);
        }
        PayOrderRow existing = orders.findByParent(token.parentOrderNo());
        if (existing != null && "PAID".equals(existing.status)) {
            return paidView(existing);
        }
        PayOrderRow order;
        try {
            order = ensureOrder(token, cmd.bizCode());
        } catch (BizException e) {
            if (PaymentError.PAY_ALREADY_PAID.code().equals(e.code())) {
                return paidView(orders.findByParent(token.parentOrderNo()));
            }
            throw e;
        }
        String lock = redis.tryLock(order.payNo, lockTtl);
        if (lock == null) {
            throw new BizException(PaymentError.PAY_IN_PROGRESS);
        }
        try {
            PayOrderRow cur = orders.findByPayNo(order.payNo);
            if ("PAID".equals(cur.status)) {
                return paidView(cur);
            }
            List<PayTransactionRow> all = txns.listByPayNo(order.payNo);
            // 零元支付单上不应有渠道尝试（金额为 0 时 start 已拒绝）；有处理中的渠道尝试时不越过它
            if (all.stream()
                    .anyMatch(t -> !INTERNAL.equals(t.provider)
                            && !TxnStatus.valueOf(t.status).isFinal())) {
                throw new BizException(PaymentError.PAY_IN_PROGRESS);
            }
            PayTransactionRow t = all.stream()
                    .filter(x -> INTERNAL.equals(x.provider) && "CREATED".equals(x.status))
                    .findFirst()
                    .orElseGet(() -> newTxn(
                            cur,
                            PaymentMethodType.NONE,
                            INTERNAL,
                            all.size() + 1,
                            new StartPaymentCommand(
                                    cmd.requestId(),
                                    token,
                                    PaymentMethodType.NONE,
                                    null,
                                    false,
                                    cmd.clientIp(),
                                    cmd.sessionId(),
                                    cmd.bizCode(),
                                    NO_PAYER_OPENID,
                                    NO_CLIENT_TYPE,
                                    NO_GOODS_DESCRIPTION),
                            SavedMethodService.Setup.NONE,
                            known(all)));
            PaymentResultProcessor.Outcome out =
                    results.succeed(t.txnNo, PaymentMappings.money(BigDecimal.ZERO, cur.currency), null, null);
            PayOrderRow after = orders.findByPayNo(cur.payNo);
            if ("PAID".equals(after.status)) {
                return paidView(after);
            }
            log.warn("zero settle not applied: payNo={} txnNo={} outcome={}", cur.payNo, t.txnNo, out);
            throw new BizException(
                    "CLOSED".equals(after.status) ? PaymentError.PAY_ORDER_CLOSED : PaymentError.PAY_IN_PROGRESS);
        } finally {
            redis.unlock(order.payNo, lock);
        }
    }

    private PaymentStartView paidView(PayOrderRow order) {
        PayTransactionRow t = order.paidTxnNo == null ? null : txns.findByTxnNo(order.paidTxnNo);
        return new PaymentStartView(
                order.payNo,
                order.paidTxnNo,
                t == null ? INTERNAL : t.provider,
                PaymentMappings.money(order.amount, order.currency),
                PaymentMappings.instant(order.expireAt),
                false,
                new FrontAction("NONE", null),
                List.of());
    }

    /**
     * 同一父单一张支付单（INSERT IGNORE 幂等）；已关闭 / 已支付拒绝；交易改价重签令牌时更新待支付金额与截止时间。
     * bizCode 为父单业务身份（交易传入，平台 SPI A4），只在建单时写入，之后不变。
     */
    private PayOrderRow ensureOrder(PayableToken token, String bizCode) {
        return s.tx(st -> {
            PayOrderRow r = new PayOrderRow();
            r.id = s.ids.nextId();
            r.payNo = s.no("PAY");
            r.parentOrderNo = token.parentOrderNo();
            r.bizType = token.bizType() == null ? "NORMAL" : token.bizType();
            r.bizCode = bizCode == null ? "" : bizCode;
            r.payerType = token.payerType().name();
            r.userId = token.payerId();
            r.amount = token.amount().amount();
            r.currency = token.amount().currency().getCurrencyCode();
            r.status = "WAIT_PAY";
            r.expireAt = PaymentMappings.utc(token.payDeadline());
            r.createdAt = s.nowUtc();
            r.updatedAt = r.createdAt;
            orders.insertIgnore(r);
            PayOrderRow o = orders.lockByPayNo(orders.findByParent(token.parentOrderNo()).payNo);
            if ("CLOSED".equals(o.status)) {
                throw new BizException(PaymentError.PAY_ORDER_CLOSED);
            }
            if ("PAID".equals(o.status)) {
                throw new BizException(PaymentError.PAY_ALREADY_PAID);
            }
            if (o.userId != token.payerId()
                    || !o.payerType.equals(token.payerType().name())) {
                throw new BizException(PaymentError.PAY_TOKEN_INVALID);
            }
            if (o.amount.compareTo(token.amount().amount()) != 0
                    || !o.expireAt.equals(PaymentMappings.utc(token.payDeadline()))) {
                orders.updateAmount(
                        o.id, o.version, token.amount().amount(), PaymentMappings.utc(token.payDeadline()), s.nowUtc());
                o = orders.findByPayNo(o.payNo);
            }
            return o;
        });
    }

    /**
     * 发起支付（持支付单锁）：先刷新处理中的尝试，仍有在途的拒绝（PAY_IN_PROGRESS）；同一渠道可继续的尝试直接复用并返回原前端动作
     * （Stripe 同额同卡、PayPal 未绑定渠道订单、微信 prepay 未过期）；否则取消旧尝试、新建尝试并向渠道建单，绑定渠道单号与前端动作。
     *
     * 建单期间尝试已被关单取消（绑定影响 0 行）时撤掉刚建的渠道单并报错，渠道单号仍记在已取消的尝试上，以便到账后自动退款。
     * PayPal 的渠道订单在落单前已建好，这里只建本地尝试。
     */
    private PaymentStartView startLocked(
            String payNo,
            PaymentMethodType method,
            String provider,
            StartPaymentCommand cmd,
            SavedMethodService.Setup setup,
            List<PaymentApi.SellerShare> split) {
        PayOrderRow order = orders.findByPayNo(payNo);
        List<PayTransactionRow> all = txns.listByPayNo(payNo);
        // 处理中不重入：先按渠道状态刷新；已没有进行中买家动作的陈旧尝试取消（见 settleInProgress），其余仍处理中提示“上一笔支付处理中”
        refreshSubmitted(all);
        all = txns.listByPayNo(payNo);
        assertNoneInFlight(all);
        // 复用优先：同一 provider、金额一致、可继续确认（CREATED 或非风控失败）且保存 / 使用的卡一致的尝试返回原前端动作
        PaymentStartView reused = reuseAttempt(order, all, provider, cmd, setup);
        if (reused != null) {
            return reused;
        }
        // 切换才新建：先取消旧的未终结尝试（含可复用但金额不一致的）
        cancelOpenAttempts(all);
        // 取消被拒（刚成功）时 cancelQuietly 已按渠道状态推进：再核对一次，避免在已成功 / 处理中的尝试旁再建一笔
        all = txns.listByPayNo(payNo);
        assertNoneInFlight(all);
        PayTransactionRow t = newTxn(order, method, provider, all.size() + 1, cmd, setup, known(all));
        if (PAYPAL.equals(provider)) {
            // 渠道订单已在落单前建好，prepare 时绑定
            return startView(order, t, null);
        }
        ChannelPaymentResult res = createChannelPayment(order, t, provider, cmd, setup, split);
        String secret = res.frontAction() == null ? null : res.frontAction().value();
        String actionType = secret == null ? null : PaymentAttempts.actionType(res.frontAction());
        // 跳转地址不复用，每次点支付重新取、旧尝试先取消，也就不留密文：支付宝的地址里有签名时间（约 1–2 KB），微信 H5 的地址只有 5 分钟有效（cn-#87）
        String stored = REDIRECT_URL.equals(actionType) ? null : secret;
        int bound = bindChannelPayment(t, res, actionType, stored);
        if (bound == 0) {
            abandonCanceledAttempt(payNo, t, res);
        }
        return startView(order, txns.findByTxnNo(t.txnNo), actionType, secret);
    }

    /** 已提交确认且已建渠道单的尝试先按渠道状态刷新（陈旧的取消）。 */
    private void refreshSubmitted(List<PayTransactionRow> all) {
        for (PayTransactionRow t : all) {
            if (confirmSubmitted(t) && t.channelPaymentId != null) {
                settleInProgress(t);
            }
        }
    }

    /** 找可复用的尝试（Stripe 同额同卡、PayPal 未绑定渠道订单、微信 prepay 未过期），返回原前端动作；没有可复用的返回 null。 */
    private PaymentStartView reuseAttempt(
            PayOrderRow order,
            List<PayTransactionRow> all,
            String provider,
            StartPaymentCommand cmd,
            SavedMethodService.Setup setup) {
        for (PayTransactionRow t : all) {
            if (STRIPE.equals(provider)
                    && PaymentAttempts.reusable(t, order.amount)
                    && sameSetup(t, setup)
                    && t.clientSecretEnc != null) {
                return startView(order, t, t.frontActionType, tokens.decrypt(t.clientSecretEnc));
            }
            // PayPal：尚未绑定渠道订单的同额尝试直接复用（同一次提交重放）；已绑定的订单不复用（每次批准是新的 PayPal 订单）
            if (PAYPAL.equals(provider)
                    && PAYPAL.equals(t.provider)
                    && "CREATED".equals(t.status)
                    && t.channelPaymentId == null
                    && t.amount.compareTo(order.amount) == 0) {
                return startView(order, t, null);
            }
            // 微信支付：同额、同一种前端动作（JSAPI / 扫码）、prepay 仍有效的尝试返回原前端动作（买家关掉支付窗再点支付）
            // 小程序与公众号的 JSAPI 参数包各签各的 AppID：只在同一发起端之间复用（cn-#68）
            if (wechat(provider)
                    && provider.equals(t.provider)
                    && wechatReusable(t, order.amount, wechatActionType(cmd))
                    && officialAccount(t.clientType) == officialAccount(cmd.clientType())) {
                return startView(order, t, t.frontActionType, tokens.decrypt(t.clientSecretEnc));
            }
        }
        return null;
    }

    /** 取消旧的未终结尝试：已建渠道单的 CREATED / FAILED 连渠道单一起取消，未建渠道单的 CREATED 只取消本地。 */
    private void cancelOpenAttempts(List<PayTransactionRow> all) {
        for (PayTransactionRow t : all) {
            if (Set.of("CREATED", "FAILED").contains(t.status) && t.channelPaymentId != null) {
                cancelQuietly(t);
            } else if ("CREATED".equals(t.status)) {
                results.cancel(t.txnNo);
            }
        }
    }

    /** 向渠道建单（事务外）；渠道没建成时本地尝试作废并抛渠道错误。 */
    private ChannelPaymentResult createChannelPayment(
            PayOrderRow order,
            PayTransactionRow t,
            String provider,
            StartPaymentCommand cmd,
            SavedMethodService.Setup setup,
            List<PaymentApi.SellerShare> split) {
        Money amount = PaymentMappings.money(order.amount, order.currency);
        ChannelPaymentResult res;
        boolean wechat = wechat(provider);
        boolean alipay = ALIPAY.equals(provider);
        try {
            res = channels.createPayment(new ChannelCreatePaymentCommand(
                    provider,
                    t.txnNo,
                    order.payNo,
                    amount,
                    wechat
                            ? Set.of(com.yuanyuan.channel.payment.api.PaymentMethodType.WECHAT_PAY)
                            : alipay
                                    ? Set.of(com.yuanyuan.channel.payment.api.PaymentMethodType.ALIPAY)
                                    : Set.of(
                                            com.yuanyuan.channel.payment.api.PaymentMethodType.CARD,
                                            com.yuanyuan.channel.payment.api.PaymentMethodType.APPLE_PAY,
                                            com.yuanyuan.channel.payment.api.PaymentMethodType.GOOGLE_PAY),
                    setup.channelCustomerId(),
                    setup.channelPaymentMethodId(),
                    "ON_SESSION".equals(setup.setupFutureUsage())
                            ? com.yuanyuan.channel.payment.api.SetupFutureUsage.ON_SESSION
                            : null,
                    CaptureMode.AUTOMATIC,
                    // 只给微信与支付宝（cn-#128、cn-#133）：Stripe 会把它当账单后缀
                    wechat || alipay ? blankToNull(cmd.goodsDescription()) : null,
                    order.parentOrderNo,
                    Map.of("parent_order_no", order.parentOrderNo),
                    wechat ? blankToNull(cmd.payerOpenId()) : null,
                    cmd.clientType(),
                    wechat ? blankToNull(cmd.clientIp()) : null,
                    split.isEmpty() ? List.of() : splits.open(t, split)));
        } catch (BizException e) {
            // 渠道没建成 PaymentIntent：本地尝试作废（不算买家付款失败，不计数）
            results.cancel(t.txnNo);
            throw PaymentAttempts.channelError(e);
        }
        return res;
    }

    /** 把渠道单号与前端动作绑定到尝试（条件更新，尝试已被取消时影响 0 行），绑定成功记连接参数。 */
    private int bindChannelPayment(PayTransactionRow t, ChannelPaymentResult res, String actionType, String stored) {
        return s.tx(st -> {
            int n = txns.bindChannelPayment(
                    t.txnNo, res.channelPaymentId(), actionType, tokens.encrypt(stored), s.nowUtc());
            if (n == 1) {
                attempts.recordConnection(t.txnNo, res.connectionId());
            }
            return n;
        });
    }

    /** 建单期间尝试已被取消：渠道单号记到已取消的尝试上，撤掉渠道单，按支付单状态报错。 */
    private void abandonCanceledAttempt(String payNo, PayTransactionRow t, ChannelPaymentResult res) {
        // 建渠道单期间尝试已被关单（或别的请求）取消（变更 iteration-5 #840）：不把前端动作交给买家，撤掉刚建的渠道单。
        // 先把渠道单号记到这条已取消的尝试上：撤单失败或建单即已扣款（已保存卡一键付款）时，回调与 tryClose 的查询
        // 按渠道单号能找到它，到账由“关闭后到账 / 重复支付”自动退款兜住
        s.tx(st -> {
            int n = txns.recordAbandonedChannelPayment(t.txnNo, res.channelPaymentId(), s.nowUtc());
            if (n == 1) {
                attempts.recordConnection(t.txnNo, res.connectionId());
            }
            return n;
        });
        abandonChannelPayment(t, res.channelPaymentId());
        PayOrderRow after = orders.findByPayNo(payNo);
        throw new BizException(
                "CLOSED".equals(after.status) ? PaymentError.PAY_ORDER_CLOSED : PaymentError.PAY_IN_PROGRESS);
    }

    private void abandonChannelPayment(PayTransactionRow t, String channelPaymentId) {
        log.warn("pay txn {} was canceled while creating channel payment {}, canceling it", t.txnNo, channelPaymentId);
        try {
            channels.cancelPayment(t.provider, channelPaymentId);
        } catch (BizException e) {
            log.error("pay txn {} could not cancel channel payment {}: {}", t.txnNo, channelPaymentId, e.code());
        }
    }

    /** 本次请求在 pay_no 锁内看到过的尝试（新建前复查用）。 */
    private static Set<String> known(List<PayTransactionRow> all) {
        Set<String> out = new java.util.HashSet<>();
        all.forEach(t -> out.add(t.txnNo));
        return out;
    }

    /** 本次微信支付应下发的前端动作：有付款人 openid 为 JSAPI，手机浏览器为 H5 跳转，否则扫码（与接入包的建单规则一致）。 */
    static String wechatActionType(StartPaymentCommand cmd) {
        if (blankToNull(cmd.payerOpenId()) != null) {
            return "WECHAT_JSAPI";
        }
        return PaymentMethodType.WECHAT_PAY.needsWechatH5(cmd.clientType()) ? REDIRECT_URL : "QR_CODE";
    }

    /** 可复用的微信支付尝试：CREATED、已建渠道单、同额、同一种前端动作、建单在 {@link #WECHAT_PREPAY_REUSE} 之内。 */
    boolean wechatReusable(PayTransactionRow t, BigDecimal amount, String actionType) {
        return wechat(t.provider)
                && "CREATED".equals(t.status)
                && t.channelPaymentId != null
                && t.clientSecretEnc != null
                && actionType.equals(t.frontActionType)
                && t.amount.compareTo(amount) == 0
                && t.createdAt != null
                && t.createdAt.isAfter(s.nowUtc().minus(WECHAT_PREPAY_REUSE));
    }

    static boolean wechat(String provider) {
        return WECHATPAY.equals(provider) || WECHATPAY_ECOMMERCE.equals(provider);
    }

    /** 公众号内付款（手机微信内置浏览器）；小程序、网页与旧数据（空）不是。 */
    static boolean officialAccount(String clientType) {
        return CLIENT_WECHAT_H5.equals(clientType);
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v;
    }

    /** 复用的尝试须与本次保存 / 使用的卡一致（PaymentIntent 的 customer、payment_method、setup_future_usage 创建后不再改）。 */
    static boolean sameSetup(PayTransactionRow t, SavedMethodService.Setup setup) {
        return java.util.Objects.equals(t.savedMethodId, setup.savedMethodId())
                && java.util.Objects.equals(t.setupFutureUsage, setup.setupFutureUsage());
    }

    private PayTransactionRow newTxn(
            PayOrderRow order,
            PaymentMethodType method,
            String provider,
            int seq,
            StartPaymentCommand cmd,
            SavedMethodService.Setup setup,
            Set<String> known) {
        PayTransactionRow t = new PayTransactionRow();
        t.id = s.ids.nextId();
        t.txnNo = s.no("TXN");
        t.payNo = order.payNo;
        t.provider = provider;
        t.method = method.name();
        t.attemptNo = 1;
        t.amount = order.amount;
        t.currency = order.currency;
        t.status = "CREATED";
        t.refundedAmount = BigDecimal.ZERO;
        t.refundingAmount = BigDecimal.ZERO;
        t.disputeLostAmount = BigDecimal.ZERO;
        t.refundHold = false;
        t.clientIp = cmd.clientIp();
        t.sessionId = cmd.sessionId();
        t.clientType = cmd.clientType();
        t.savedMethodId = setup.savedMethodId();
        t.setupFutureUsage = setup.setupFutureUsage();
        t.channelCustomerId = setup.channelCustomerId();
        t.createdAt = s.nowUtc();
        t.updatedAt = t.createdAt;
        t.version = 0;
        // 支付单行锁内复查再插入（变更 iteration-5 #840）：关单（PayCloseService.tryClose）在同一行锁内核对未终结尝试后才关，
        // 两边串行——关单在先则这里看到 CLOSED，插入在先则关单看到这笔尝试返回 PAYING。pay_no 的 Redis 锁过期后并发进来的请求
        // 新建的未终结尝试（本次没看到过的）也在这里挡住
        s.tx(st -> {
            PayOrderRow locked = orders.lockByPayNo(order.payNo);
            if ("CLOSED".equals(locked.status)) {
                throw new BizException(PaymentError.PAY_ORDER_CLOSED);
            }
            if ("PAID".equals(locked.status)) {
                throw new BizException(PaymentError.PAY_ALREADY_PAID);
            }
            for (PayTransactionRow x : txns.listByPayNo(order.payNo)) {
                if ("SUCCEEDED".equals(x.status)) {
                    throw new BizException(PaymentError.PAY_ALREADY_PAID);
                }
                if (!known.contains(x.txnNo) && Set.of("CREATED", "PROCESSING").contains(x.status)) {
                    throw new BizException(PaymentError.PAY_IN_PROGRESS);
                }
            }
            return txns.insert(t);
        });
        log.info("pay txn created: payNo={} txnNo={} seq={}", order.payNo, t.txnNo, seq);
        return t;
    }

    private PaymentStartView startView(PayOrderRow order, PayTransactionRow t, String clientSecret) {
        return startView(order, t, null, clientSecret);
    }

    /** @param actionType 前端动作类型，为空即 CLIENT_SECRET（中国站 cn-#29 之前的尝试没有记类型） */
    private PaymentStartView startView(PayOrderRow order, PayTransactionRow t, String actionType, String clientSecret) {
        return new PaymentStartView(
                order.payNo,
                t.txnNo,
                t.provider,
                PaymentMappings.money(order.amount, order.currency),
                PaymentMappings.instant(order.expireAt),
                true,
                clientSecret == null
                        ? new FrontAction("NONE", null)
                        : new FrontAction(actionType == null ? "CLIENT_SECRET" : actionType, clientSecret),
                "BUYER".equals(order.payerType) ? savedMethods.listSavedMethods(order.userId) : List.of());
    }

    private static void assertNoneInFlight(List<PayTransactionRow> all) {
        if (all.stream().anyMatch(t -> "SUCCEEDED".equals(t.status))) {
            throw new BizException(PaymentError.PAY_ALREADY_PAID);
        }
        if (all.stream().anyMatch(t -> "PROCESSING".equals(t.status))) {
            throw new BizException(PaymentError.PAY_IN_PROGRESS);
        }
    }

    /** 已提交确认、结果未定（PROCESSING，或 requires_action 事件未到仍为 CREATED）。 */
    private static boolean confirmSubmitted(PayTransactionRow t) {
        return "PROCESSING".equals(t.status) || "CREATED".equals(t.status) && t.confirmSubmittedAt != null;
    }

    /**
     * 再次发起支付时处理上一笔进行中的尝试（review 跟进 B，变更 iteration-4 #181；Stripe 建议放弃的 PaymentIntent 取消后重新收款）：
     * 渠道已回到 requires_payment_method（确认失败而事件丢失、或确认未到达渠道）且确认提交已超过 {@link #CONFIRM_IN_FLIGHT}（确认请求不再在途）→ 取消；
     * 停在 requires_action（3DS）且确认提交已超过 {@link #STALE_ACTION} → 视为买家放弃（关掉了验证页），取消；
     * 刚提交的 3DS 不打断（多窗口 / 双击时不能把正在进行的验证取消）。取消被拒（刚成功）由 cancelQuietly 刷新推进，调用方随后复查。
     */
    private void settleInProgress(PayTransactionRow t) {
        ChannelPaymentQueryResult q;
        try {
            q = channels.queryPayment(t.provider, t.channelPaymentId);
            results.apply(t.txnNo, q);
        } catch (BizException e) {
            log.warn("query payment {} failed: {}", t.txnNo, e.code());
            return;
        }
        PayTransactionRow cur = txns.findByTxnNo(t.txnNo);
        boolean stale = switch (q.status()) {
            case REQUIRES_PAYMENT_METHOD -> submittedBefore(cur, s.now().minus(CONFIRM_IN_FLIGHT));
            case REQUIRES_ACTION -> submittedBefore(cur, s.now().minus(STALE_ACTION));
            default -> false;
        };
        if (stale && confirmSubmitted(cur)) {
            log.info("pay txn {} is stale ({}), canceling so the buyer can pay again", t.txnNo, q.status());
            cancelQuietly(cur);
        }
    }

    private static boolean submittedBefore(PayTransactionRow t, Instant before) {
        LocalDateTime at = t.confirmSubmittedAt != null ? t.confirmSubmittedAt : t.updatedAt;
        return at != null && PaymentMappings.instant(at).isBefore(before);
    }

    private void cancelQuietly(PayTransactionRow t) {
        try {
            channels.cancelPayment(t.provider, t.channelPaymentId);
            results.cancel(t.txnNo);
        } catch (BizException e) {
            // 已成功等状态不允许取消：刷新后由状态机判定（成功则走只认一笔成功 / 重复支付退款）
            attempts.refresh(t);
        }
    }
}
