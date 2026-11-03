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
import com.yuanyuan.common.paytoken.PayableToken;
import com.yuanyuan.payment.api.FailReason;
import com.yuanyuan.payment.api.PaymentApi.ConfirmPaymentCommand;
import com.yuanyuan.payment.api.PaymentApi.FrontAction;
import com.yuanyuan.payment.api.PaymentApi.PaymentConfirmView;
import com.yuanyuan.payment.api.PaymentApi.PaymentMethodPreviewView;
import com.yuanyuan.payment.api.PaymentApi.PaymentStartView;
import com.yuanyuan.payment.api.PaymentApi.PreparePaymentMethodCommand;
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
 * 渠道调用一律在数据库事务之外；同一 pay_no 的建尝试用 Redis 锁防多端并发。一期渠道固定 stripe（ChannelRouter / provider_route 随第二渠道加入）。
 */
@Component
class CheckoutPaymentService {

    private static final Logger log = LoggerFactory.getLogger(CheckoutPaymentService.class);
    static final String PROVIDER = "stripe";
    private static final Duration LOCK_TTL = Duration.ofSeconds(30);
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

    CheckoutPaymentService(
            PaySupport s,
            PayOrderMapper orders,
            PayTransactionMapper txns,
            ChannelPaymentApi channels,
            PaymentResultProcessor results,
            PayTokens tokens,
            PayRedis redis,
            SavedMethodService savedMethods) {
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
        PaymentMethodType method = cmd.method() == null ? PaymentMethodType.CARD : cmd.method();
        if (!EnumSet.of(PaymentMethodType.CARD, PaymentMethodType.APPLE_PAY, PaymentMethodType.GOOGLE_PAY)
                .contains(method)) {
            throw new BizException(PaymentError.PAY_CAPABILITY_UNSUPPORTED);
        }
        PayOrderRow order = ensureOrder(token);
        // 已保存的支付方式（切片 P A28）：校验归属、确保渠道 Customer（事务外）；只对买家付款开放
        SavedMethodService.Setup setup = "BUYER".equals(order.payerType)
                ? savedMethods.setupFor(PROVIDER, order.userId, cmd.savedMethodId(), cmd.savePaymentMethod())
                : SavedMethodService.Setup.NONE;
        String lock = redis.tryLock(order.payNo, LOCK_TTL);
        if (lock == null) {
            throw new BizException(PaymentError.PAY_IN_PROGRESS);
        }
        try {
            return startLocked(order.payNo, method, cmd, setup);
        } finally {
            redis.unlock(order.payNo, lock);
        }
    }

    /** 同一父单一张支付单（INSERT IGNORE 幂等）；已关闭 / 已支付拒绝；交易改价重签令牌时更新待支付金额与截止时间。 */
    private PayOrderRow ensureOrder(PayableToken token) {
        return s.tx(st -> {
            PayOrderRow r = new PayOrderRow();
            r.id = s.ids.nextId();
            r.payNo = s.no("PAY");
            r.parentOrderNo = token.parentOrderNo();
            r.bizType = token.bizType() == null ? "NORMAL" : token.bizType();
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
            String payNo, PaymentMethodType method, StartPaymentCommand cmd, SavedMethodService.Setup setup) {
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
            if (reusable(t, order.amount) && sameSetup(t, setup) && t.clientSecretEnc != null) {
                return startView(order, t, tokens.decrypt(t.clientSecretEnc));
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
        PayTransactionRow t = newTxn(order, method, all.size() + 1, cmd, setup);
        Money amount = PaymentMappings.money(order.amount, order.currency);
        ChannelPaymentResult res;
        try {
            res = channels.createPayment(new ChannelCreatePaymentCommand(
                    PROVIDER,
                    t.txnNo,
                    payNo,
                    amount,
                    Set.of(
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
                    Map.of("parent_order_no", order.parentOrderNo)));
        } catch (BizException e) {
            // 渠道没建成 PaymentIntent：本地尝试作废（不算买家付款失败，不计数）
            results.cancel(t.txnNo);
            throw channelError(e);
        }
        String secret = res.frontAction() == null ? null : res.frontAction().value();
        s.tx(st -> txns.bindChannelPayment(t.txnNo, res.channelPaymentId(), tokens.encrypt(secret), s.nowUtc()));
        return startView(order, txns.findByTxnNo(t.txnNo), secret);
    }

    static boolean reusable(PayTransactionRow t, BigDecimal amount) {
        boolean statusOk =
                "CREATED".equals(t.status) || "FAILED".equals(t.status) && !"RISK_BLOCKED".equals(t.failCode);
        return statusOk && PROVIDER.equals(t.provider) && t.channelPaymentId != null && t.amount.compareTo(amount) == 0;
    }

    /** 复用的尝试须与本次保存 / 使用的卡一致（PaymentIntent 的 customer、payment_method、setup_future_usage 创建后不再改）。 */
    static boolean sameSetup(PayTransactionRow t, SavedMethodService.Setup setup) {
        return java.util.Objects.equals(t.savedMethodId, setup.savedMethodId())
                && java.util.Objects.equals(t.setupFutureUsage, setup.setupFutureUsage());
    }

    private PayTransactionRow newTxn(
            PayOrderRow order,
            PaymentMethodType method,
            int seq,
            StartPaymentCommand cmd,
            SavedMethodService.Setup setup) {
        PayTransactionRow t = new PayTransactionRow();
        t.id = s.ids.nextId();
        t.txnNo = s.no("TXN");
        t.payNo = order.payNo;
        t.provider = PROVIDER;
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
        s.tx(st -> txns.insert(t));
        log.info("pay txn created: payNo={} txnNo={} seq={}", order.payNo, t.txnNo, seq);
        return t;
    }

    private PaymentStartView startView(PayOrderRow order, PayTransactionRow t, String clientSecret) {
        return new PaymentStartView(
                order.payNo,
                t.txnNo,
                t.provider,
                PaymentMappings.money(order.amount, order.currency),
                PaymentMappings.instant(order.expireAt),
                true,
                new FrontAction("CLIENT_SECRET", clientSecret),
                "BUYER".equals(order.payerType) ? savedMethods.listSavedMethods(order.userId) : List.of());
    }

    // ---------- preparePaymentMethod ----------

    PaymentMethodPreviewView prepare(PreparePaymentMethodCommand cmd) {
        PayOrderRow order = ownedOrder(cmd.payNo(), cmd.userId());
        PayTransactionRow t = txnOf(order, cmd.txnNo());
        if ("PROCESSING".equals(t.status)) {
            throw new BizException(PaymentError.PAY_IN_PROGRESS);
        }
        if (!reusable(t, t.amount)) {
            throw new BizException(PaymentError.PAY_TOKEN_INVALID);
        }
        List<PayRedis.Dim> dims = List.of(
                new PayRedis.Dim("SESSION", cmd.sessionId()),
                new PayRedis.Dim("USER", String.valueOf(cmd.userId())),
                new PayRedis.Dim("IP", cmd.clientIp()));
        PayRedis.Level level = redis.level(dims);
        if (level == PayRedis.Level.BLOCK) {
            throw new BizException(PaymentError.PAY_CAPTCHA_REQUIRED);
        }
        // 人机验证令牌的校验在用户模块（RiskApi.verifyChallenge），支付不能调用；迭代 2 只要求带令牌，不校验（变更 #65）
        if (level == PayRedis.Level.CHALLENGE
                && (cmd.captchaToken() == null || cmd.captchaToken().isBlank())) {
            return new PaymentMethodPreviewView(t.txnNo, null, null, null, true);
        }
        if (t.savedMethodId != null) {
            return prepareSaved(order, t);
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
        SavedMethodService.Setup saved = savedMethods.setupFor(PROVIDER, order.userId, t.savedMethodId, false);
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

    // ---------- confirmPayment ----------

    PaymentConfirmView confirm(ConfirmPaymentCommand cmd) {
        PayOrderRow order = ownedOrder(cmd.payNo(), cmd.userId());
        PayTransactionRow t = txnOf(order, cmd.txnNo());
        Instant now = s.now();
        if (now.isAfter(PaymentMappings.instant(order.expireAt).plus(CONFIRM_GRACE))) {
            throw new BizException(PaymentError.PAY_DEADLINE_EXCEEDED);
        }
        tokens.verifyRisk(cmd.riskTicket(), order.parentOrderNo, t.txnNo, t.cardFingerprint, now);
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
            // 渠道不可用：请求可能已到达渠道，尝试保持处理中，由兜底查询（PendingTxnQueryJob）推进
            throw channelError(e);
        }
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
                    new FrontAction("CLIENT_SECRET", res.frontAction().value()),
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
