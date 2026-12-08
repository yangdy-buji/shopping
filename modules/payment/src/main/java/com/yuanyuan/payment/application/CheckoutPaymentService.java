package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.CaptureMode;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelConfirmCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelCreatePaymentCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentQueryResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.PaymentMethodPreview;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.model.CardMinimum;
import com.yuanyuan.common.paytoken.PayableToken;
import com.yuanyuan.payment.api.FailReason;
import com.yuanyuan.payment.api.PaymentApi.ConfirmPaymentCommand;
import com.yuanyuan.payment.api.PaymentApi.CreateWalletOrderCommand;
import com.yuanyuan.payment.api.PaymentApi.FrontAction;
import com.yuanyuan.payment.api.PaymentApi.PaymentConfirmView;
import com.yuanyuan.payment.api.PaymentApi.PaymentMethodPreviewView;
import com.yuanyuan.payment.api.PaymentApi.PaymentStartView;
import com.yuanyuan.payment.api.PaymentApi.PreparePaymentMethodCommand;
import com.yuanyuan.payment.api.PaymentApi.SettleZeroCommand;
import com.yuanyuan.payment.api.PaymentApi.StartPaymentCommand;
import com.yuanyuan.payment.api.PaymentApi.WalletOrderStartView;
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
 * 卡与钱包 → stripe；PAYPAL → paypal。
 *
 * <p>PayPal（支付“PayPal 渠道”支付时序，变更 iteration-5 #102）：渠道订单在落单前由 {@link #createWalletOrder} 建好、买家已在 PayPal 批准；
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
    /** 微信 prepay_id / code_url 有效期 2 小时：复用同额尝试只在此时长内（留 10 分钟余量）。 */
    static final Duration WECHAT_PREPAY_REUSE = Duration.ofMinutes(110);

    static final String CLIENT_MINIPROGRAM = "miniprogram";
    static final String CLIENT_APP = "app";
    /** 支付宝（中国站 C3-2，cn-#32）：电脑 / 手机网站支付，前端动作是跳转地址。 */
    static final String ALIPAY = "alipay";
    /** 内部“无需支付”没有付款人 openid 与发起端（带 bizCode 的 api record 主代码不以字面量 null 收尾，BizCodeConstructorGuardTest）。 */
    static final String NO_PAYER_OPENID = null;

    static final String NO_CLIENT_TYPE = null;
    /** 内部“无需支付”（零元单，变更 iteration-5 #781）：没有渠道，不调用 ChannelPaymentApi，不参与路由、对账与退款。 */
    static final String INTERNAL = "internal";

    /**
     * pay_no 锁的缺省时长（变更 iteration-5 #840）：锁内可能连调四五次渠道（刷新、取消旧尝试、建单），单次最坏约 24 秒（Stripe 读超时 10 秒、
     * 重试 1 次），原来的 30 秒会在锁内过期。锁只用来减少并发调渠道；关单与重复发起的正确性靠新建与绑定尝试时的支付单行锁复查。
     */
    static final Duration DEFAULT_LOCK_TTL = Duration.ofMinutes(2);

    private static final Duration CONFIRM_GRACE = Duration.ofMinutes(1);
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
    private final Duration lockTtl;

    CheckoutPaymentService(
            PaySupport s,
            PayOrderMapper orders,
            PayTransactionMapper txns,
            ChannelPaymentApi channels,
            PaymentResultProcessor results,
            PayTokens tokens,
            PayRedis redis,
            SavedMethodService savedMethods,
            ChannelRouter router) {
        this(s, orders, txns, channels, results, tokens, redis, savedMethods, router, DEFAULT_LOCK_TTL);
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
            @org.springframework.beans.factory.annotation.Value("${shop.payment.start-lock-ttl:PT2M}")
                    Duration lockTtl) {
        this.lockTtl = lockTtl == null || lockTtl.isZero() || lockTtl.isNegative() ? DEFAULT_LOCK_TTL : lockTtl;
        this.router = router;
        this.s = s;
        this.orders = orders;
        this.txns = txns;
        this.channels = channels;
        this.results = results;
        this.tokens = tokens;
        this.redis = redis;
        this.savedMethods = savedMethods;
    }

    // ---------- startPayment ----------

    PaymentStartView start(StartPaymentCommand cmd) {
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
        // 支付宝只有网页跳转（电脑 / 手机网站支付）：微信小程序里不能用，App 支付没做（cn-#32）
        if (method == PaymentMethodType.ALIPAY
                && (CLIENT_MINIPROGRAM.equals(cmd.clientType()) || CLIENT_APP.equals(cmd.clientType()))) {
            throw new BizException(PaymentError.PAY_CAPABILITY_UNSUPPORTED);
        }
        // 小程序只能用 JSAPI 调起（wx.requestPayment），须有付款人 openid；网页 / App 没有时走扫码（cn-#31）
        if (method == PaymentMethodType.WECHAT_PAY
                && CLIENT_MINIPROGRAM.equals(cmd.clientType())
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
        String provider = router.route(method, token.amount(), token.payerId());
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
            return startLocked(order.payNo, method, provider, cmd, setup);
        } finally {
            redis.unlock(order.payNo, lock);
        }
    }

    // ---------- 零元单：内部“无需支付”（变更 iteration-5 #781） ----------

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
                                    NO_CLIENT_TYPE),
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

    private PaymentStartView startLocked(
            String payNo,
            PaymentMethodType method,
            String provider,
            StartPaymentCommand cmd,
            SavedMethodService.Setup setup) {
        PayOrderRow order = orders.findByPayNo(payNo);
        List<PayTransactionRow> all = txns.listByPayNo(payNo);
        // 处理中不重入：先按渠道状态刷新；已没有进行中买家动作的陈旧尝试取消（见 settleInProgress），其余仍处理中提示“上一笔支付处理中”
        for (PayTransactionRow t : all) {
            if (confirmSubmitted(t) && t.channelPaymentId != null) {
                settleInProgress(t);
            }
        }
        all = txns.listByPayNo(payNo);
        assertNoneInFlight(all);
        // 复用优先：同一 provider、金额一致、可继续确认（CREATED 或非风控失败）且保存 / 使用的卡一致的尝试返回原前端动作
        for (PayTransactionRow t : all) {
            if (STRIPE.equals(provider)
                    && reusable(t, order.amount)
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
            if (WECHATPAY.equals(provider) && wechatReusable(t, order.amount, wechatActionType(cmd))) {
                return startView(order, t, t.frontActionType, tokens.decrypt(t.clientSecretEnc));
            }
        }
        // 切换才新建：先取消旧的未终结尝试（含可复用但金额不一致的）
        for (PayTransactionRow t : all) {
            if (Set.of("CREATED", "FAILED").contains(t.status) && t.channelPaymentId != null) {
                cancelQuietly(t);
            } else if ("CREATED".equals(t.status)) {
                results.cancel(t.txnNo);
            }
        }
        // 取消被拒（刚成功）时 cancelQuietly 已按渠道状态推进：再核对一次，避免在已成功 / 处理中的尝试旁再建一笔
        all = txns.listByPayNo(payNo);
        assertNoneInFlight(all);
        PayTransactionRow t = newTxn(order, method, provider, all.size() + 1, cmd, setup, known(all));
        if (PAYPAL.equals(provider)) {
            // 渠道订单已在落单前建好，prepare 时绑定
            return startView(order, t, null);
        }
        Money amount = PaymentMappings.money(order.amount, order.currency);
        ChannelPaymentResult res;
        boolean wechat = WECHATPAY.equals(provider);
        boolean alipay = ALIPAY.equals(provider);
        try {
            res = channels.createPayment(new ChannelCreatePaymentCommand(
                    provider,
                    t.txnNo,
                    payNo,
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
                    null,
                    order.parentOrderNo,
                    Map.of("parent_order_no", order.parentOrderNo),
                    wechat ? blankToNull(cmd.payerOpenId()) : null,
                    cmd.clientType()));
        } catch (BizException e) {
            // 渠道没建成 PaymentIntent：本地尝试作废（不算买家付款失败，不计数）
            results.cancel(t.txnNo);
            throw channelError(e);
        }
        String secret = res.frontAction() == null ? null : res.frontAction().value();
        String actionType = secret == null ? null : actionType(res.frontAction());
        // 支付宝的跳转地址不复用（地址里有签名时间，每次点支付重新签；旧尝试先取消），也就不留密文（地址约 1–2 KB）
        String stored = alipay ? null : secret;
        int bound = s.tx(st -> {
            int n = txns.bindChannelPayment(
                    t.txnNo, res.channelPaymentId(), actionType, tokens.encrypt(stored), s.nowUtc());
            if (n == 1) {
                recordConnection(t.txnNo, res.connectionId());
            }
            return n;
        });
        if (bound == 0) {
            // 建渠道单期间尝试已被关单（或别的请求）取消（变更 iteration-5 #840）：不把前端动作交给买家，撤掉刚建的渠道单。
            // 先把渠道单号记到这条已取消的尝试上：撤单失败或建单即已扣款（已保存卡一键付款）时，回调与 tryClose 的查询
            // 按渠道单号能找到它，到账由“关闭后到账 / 重复支付”自动退款兜住
            s.tx(st -> {
                int n = txns.recordAbandonedChannelPayment(t.txnNo, res.channelPaymentId(), s.nowUtc());
                if (n == 1) {
                    recordConnection(t.txnNo, res.connectionId());
                }
                return n;
            });
            abandonChannelPayment(t, res.channelPaymentId());
            PayOrderRow after = orders.findByPayNo(payNo);
            throw new BizException(
                    "CLOSED".equals(after.status) ? PaymentError.PAY_ORDER_CLOSED : PaymentError.PAY_IN_PROGRESS);
        }
        return startView(order, txns.findByTxnNo(t.txnNo), actionType, secret);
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

    /** 记下渠道调用选中的收款连接（平台 SPI 计划 M5；旧实现不返回连接，为空时不写）。 */
    private void recordConnection(String txnNo, String connectionId) {
        if (connectionId != null && !connectionId.isBlank()) {
            txns.recordConnection(txnNo, connectionId);
        }
    }

    static boolean reusable(PayTransactionRow t, BigDecimal amount) {
        boolean statusOk =
                "CREATED".equals(t.status) || "FAILED".equals(t.status) && !"RISK_BLOCKED".equals(t.failCode);
        return statusOk && STRIPE.equals(t.provider) && t.channelPaymentId != null && t.amount.compareTo(amount) == 0;
    }

    /** 本次微信支付应下发的前端动作：有付款人 openid 为 JSAPI，否则扫码（与接入包的建单规则一致）。 */
    static String wechatActionType(StartPaymentCommand cmd) {
        return blankToNull(cmd.payerOpenId()) != null ? "WECHAT_JSAPI" : "QR_CODE";
    }

    /** 可复用的微信支付尝试：CREATED、已建渠道单、同额、同一种前端动作、建单在 {@link #WECHAT_PREPAY_REUSE} 之内。 */
    boolean wechatReusable(PayTransactionRow t, BigDecimal amount, String actionType) {
        return WECHATPAY.equals(t.provider)
                && "CREATED".equals(t.status)
                && t.channelPaymentId != null
                && t.clientSecretEnc != null
                && actionType.equals(t.frontActionType)
                && t.amount.compareTo(amount) == 0
                && t.createdAt != null
                && t.createdAt.isAfter(s.nowUtc().minus(WECHAT_PREPAY_REUSE));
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

    /** 渠道前端动作的类型名（与 payment api 的 FrontAction.type 同名；Stripe 为 CLIENT_SECRET）。 */
    static String actionType(com.yuanyuan.channel.payment.api.ChannelPaymentApi.FrontAction fa) {
        return fa == null || fa.type() == null ? "CLIENT_SECRET" : fa.type().name();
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

    // ---------- preparePaymentMethod ----------

    PaymentMethodPreviewView prepare(PreparePaymentMethodCommand cmd) {
        PayOrderRow order = ownedOrder(cmd.payNo(), cmd.userId());
        PayTransactionRow t = txnOf(order, cmd.txnNo());
        if ("PROCESSING".equals(t.status)) {
            throw new BizException(PaymentError.PAY_IN_PROGRESS);
        }
        boolean paypal = PAYPAL.equals(t.provider);
        if (paypal ? !"CREATED".equals(t.status) : !reusable(t, t.amount)) {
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
            throw channelError(e);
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
            throw channelError(e);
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

    // ---------- 钱包订单（落单前） ----------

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
            throw channelError(e);
        }
        return new WalletOrderStartView(provider, w.channelOrderId(), w.approveUrl(), w.amount());
    }

    // ---------- confirmPayment ----------

    PaymentConfirmView confirm(ConfirmPaymentCommand cmd) {
        PayOrderRow order = ownedOrder(cmd.payNo(), cmd.userId());
        PayTransactionRow t = txnOf(order, cmd.txnNo());
        Instant now = s.now();
        if (now.isAfter(PaymentMappings.instant(order.expireAt).plus(CONFIRM_GRACE))) {
            throw new BizException(PaymentError.PAY_DEADLINE_EXCEEDED);
        }
        tokens.verifyRisk(cmd.riskTicket(), order.parentOrderNo, t.txnNo, t.cardFingerprint, now);
        if (PAYPAL.equals(t.provider)
                && (t.channelPaymentId == null || !t.channelPaymentId.equals(cmd.confirmationToken()))) {
            throw new BizException(PaymentError.PAY_WALLET_ORDER_INVALID);
        }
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
        // 熔断打开时确定发不出去：不写“已提交”，尝试保持原状，买家稍后可以直接重试（否则要等兜底查询把它推进，变更 iteration-5 #450）
        if (!channels.isAccepting(t.provider)) {
            throw new BizException(PaymentError.PAY_CHANNEL_UNAVAILABLE);
        }
        int n = s.tx(st -> txns.markConfirmSubmitted(t.txnNo, tokenHash, cmd.clientIp(), cmd.sessionId(), s.nowUtc()));
        if (n == 0) {
            throw new BizException(PaymentError.PAY_IN_PROGRESS);
        }
        ChannelPaymentResult res;
        try {
            res = channels.confirmPayment(new ChannelConfirmCommand(
                    t.provider, t.txnNo, t.channelPaymentId, saved ? null : cmd.confirmationToken()));
        } catch (BizException e) {
            if (ChannelPaymentError.CHANNEL_PAYMENT_STATE.code().equals(e.code())) {
                refresh(txns.findByTxnNo(t.txnNo));
                return view(order, txns.findByTxnNo(t.txnNo));
            }
            if (ChannelPaymentError.CHANNEL_PAYMENT_TOKEN_INVALID.code().equals(e.code())) {
                results.fail(t.txnNo, FailReason.UNKNOWN, e.code());
            }
            // 熔断挡下（半开名额已满、或检查之后才打开）：确定没发出，撤回提交，买家可以直接重试（变更 iteration-5 #451）
            if (ChannelPaymentError.notSent(e)) {
                s.tx(st -> txns.revertConfirmSubmitted(t.txnNo, tokenHash, s.nowUtc()));
                throw channelError(e);
            }
            // 渠道不可用：请求可能已到达渠道，尝试保持处理中，由兜底查询（PendingTxnQueryJob）推进
            throw channelError(e);
        }
        recordConnection(t.txnNo, res.connectionId());
        switch (res.status()) {
            case SUCCEEDED -> refresh(txns.findByTxnNo(t.txnNo));
            case FAILED, REQUIRES_PAYMENT_METHOD ->
                results.fail(t.txnNo, PaymentMappings.toFailReason(res.failReason()), res.channelFailCode());
            case CANCELED -> results.cancel(t.txnNo);
            case REQUIRES_ACTION, PROCESSING -> {
                // 3DS 进行中或异步到账：保持 PROCESSING，结果以 webhook 为准
            }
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
                            actionType(res.frontAction()), res.frontAction().value()),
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

    // ---------- 公共 ----------

    /** 按渠道最新状态推进（失败时不影响主流程）。 */
    void refresh(PayTransactionRow t) {
        if (t == null || t.channelPaymentId == null) {
            return;
        }
        try {
            results.apply(t.txnNo, channels.queryPayment(t.provider, t.channelPaymentId));
        } catch (BizException e) {
            log.warn("query payment {} failed: {}", t.txnNo, e.code());
        }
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
            refresh(t);
        }
    }

    private PayOrderRow ownedOrder(String payNo, long userId) {
        PayOrderRow o = payNo == null ? null : orders.findByPayNo(payNo);
        if (o == null || o.userId != userId) {
            throw new BizException(PaymentError.PAY_ORDER_NOT_FOUND);
        }
        if ("CLOSED".equals(o.status)) {
            throw new BizException(PaymentError.PAY_ORDER_CLOSED);
        }
        if ("PAID".equals(o.status)) {
            throw new BizException(PaymentError.PAY_ALREADY_PAID);
        }
        return o;
    }

    private PayTransactionRow txnOf(PayOrderRow order, String txnNo) {
        PayTransactionRow t = txnNo == null ? null : txns.findByTxnNo(txnNo);
        if (t == null || !t.payNo.equals(order.payNo)) {
            throw new BizException(PaymentError.PAY_ORDER_NOT_FOUND);
        }
        return t;
    }

    static BizException channelError(BizException e) {
        if (ChannelPaymentError.CHANNEL_PAYMENT_TOKEN_INVALID.code().equals(e.code())) {
            return new BizException(PaymentError.PAY_TOKEN_INVALID);
        }
        if (ChannelPaymentError.CHANNEL_PAYMENT_STATE.code().equals(e.code())) {
            return new BizException(PaymentError.PAY_IN_PROGRESS);
        }
        return new BizException(PaymentError.PAY_CHANNEL_UNAVAILABLE);
    }
}
