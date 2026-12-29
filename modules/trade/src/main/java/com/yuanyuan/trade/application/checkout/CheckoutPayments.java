package com.yuanyuan.trade.application.checkout;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.log.BizLogContext;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.paytoken.PayTokenSigner;
import com.yuanyuan.common.paytoken.PayableToken;
import com.yuanyuan.common.paytoken.PayerType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.PaymentMethodType;
import com.yuanyuan.payment.api.TxnStatus;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.trade.api.CheckoutApi.CheckPaymentRiskCommand;
import com.yuanyuan.trade.api.CheckoutApi.RiskTicketView;
import com.yuanyuan.trade.api.CheckoutApi.SubmitOrderView;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.application.order.GoodsText;
import com.yuanyuan.trade.application.order.OrderBizCodeService;
import com.yuanyuan.trade.application.order.OrderLines;
import com.yuanyuan.trade.domain.CheckoutSession;
import com.yuanyuan.trade.domain.CheckoutSnapshot;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import com.yuanyuan.trade.infrastructure.TradeSqlMapper;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.api.UserError;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 支付编排：下单即支付与重新支付共用（卡 / PayPal、微信与支付宝、零元单、PayPal 落单前建单）。
 *
 * <p>不在事务内调用支付与风控，只有支付单号回写是短事务；支付失败返回 FAILED、不抛异常（订单已提交），结果以支付成功事件为准。
 */
@Service
public class CheckoutPayments {

    private static final Logger log = LoggerFactory.getLogger(CheckoutPayments.class);

    private final CheckoutStore store;
    private final TradeSqlMapper sql;
    private final PaymentApi payment;
    private final RiskApi risk;
    private final PayTokenSigner signer;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final OrderBizCodeService bizCodes;
    private final CheckoutPaymentRisk paymentRisk;
    private final OrderLines orderLines;

    /** 卡 / PayPal 不带商品描述。 */
    private static final String NO_GOODS_DESCRIPTION = null;

    CheckoutPayments(
            CheckoutStore store,
            TradeSqlMapper sql,
            PaymentApi payment,
            RiskApi risk,
            PayTokenSigner signer,
            TransactionTemplate tx,
            Clock clock,
            OrderBizCodeService bizCodes,
            CheckoutPaymentRisk paymentRisk,
            OrderLines orderLines) {
        this.store = store;
        this.sql = sql;
        this.payment = payment;
        this.risk = risk;
        this.signer = signer;
        this.tx = tx;
        this.clock = clock;
        this.bizCodes = bizCodes;
        this.paymentRisk = paymentRisk;
        this.orderLines = orderLines;
    }

    /** 支付编排的输入（下单即支付与重新支付共用）。 */
    public record PayRequest(
            String parentOrderNo,
            List<String> orderNos,
            Money amount,
            Instant payDeadline,
            long userId,
            CheckoutApi.PaymentMethodConfirmation paymentMethod,
            String captchaToken,
            String requestId,
            String clientIp,
            String sessionId,
            String deviceId,
            boolean captchaVerified) {

        public PayRequest(
                String parentOrderNo,
                List<String> orderNos,
                Money amount,
                Instant payDeadline,
                long userId,
                CheckoutApi.PaymentMethodConfirmation paymentMethod,
                String captchaToken,
                String requestId,
                String clientIp,
                String sessionId,
                String deviceId) {
            this(
                    parentOrderNo,
                    orderNos,
                    amount,
                    payDeadline,
                    userId,
                    paymentMethod,
                    captchaToken,
                    requestId,
                    clientIp,
                    sessionId,
                    deviceId,
                    false);
        }
    }

    /**
     * 转给支付的人机验证令牌（变更 iteration-4 #300、iteration-5 #848）：支付不能调用户模块校验令牌（#65），只检查“带了令牌”，
     * 所以只转交校验过的令牌：提交时已通过（captchaVerified），或人机验证启用且经 RiskApi.verifyChallenge 通过。
     * 人机验证未启用时任何令牌都不转交——否则随便一个字符串就能绕过支付的失败计数挑战；按 RiskApi 的口径，未启用时 CHALLENGE 即“稍后再试”。
     */
    String captchaForPayment(PayRequest req) {
        String token = req.captchaToken();
        if (token == null || token.isBlank()) {
            return null;
        }
        if (req.captchaVerified()) {
            return token;
        }
        if (risk.challengeConfig().provider() == null) {
            return null;
        }
        return risk.verifyChallenge("PAY:" + req.parentOrderNo(), token, req.clientIp()) ? token : null;
    }

    /**
     * startPayment → preparePaymentMethod → checkPaymentRisk → confirmPayment；支付失败返回 FAILED，不抛异常（订单已提交）。
     *
     * <p>PayableToken 由交易签名（父单号、应付金额、截止时间），支付模块只认签名金额，防止前端篡改；令牌只在服务端使用、不下发浏览器
     * （变更 iteration-2 #87）。requestId = 父单号:submitToken，作为支付侧幂等键。3DS 等需要买家操作时返回 REQUIRES_ACTION 与下一步。
     * 支付结果最终以支付成功事件为准，本方法返回的状态只用于页面跳转。
     */
    public SubmitOrderView pay(PayRequest req) {
        // 支付单按父单建，取父单业务身份（各子单身份的最近公共祖先，平台 SPI A4，platform-spi #16）；只在建支付单时写入。
        // 支付编排期间日志带业务身份（MDC biz_code，A7，platform-spi #62）
        String bizCode = bizCodes.parentBizCode(req.parentOrderNo());
        try (BizLogContext.Scope ignored = BizLogContext.open(bizCode)) {
            log.info(
                    "pay order: parent={}, orders={}, amount={}",
                    req.parentOrderNo(),
                    req.orderNos(),
                    req.amount() == null ? null : req.amount().amount());
            return payWithBizCode(req, bizCode);
        }
    }

    /**
     * 下单后立即支付：签发应付令牌；应付为 0 走零元单，未选支付方式返回 PAYMENT_METHOD_REQUIRED，微信支付、支付宝（买家在渠道侧付款）走 payInChannel。
     * 其余依次发起支付（先记支付单号）、准备支付方式、风控、确认，返回提交结果（成功、处理中、需要买家动作或失败原因）。
     *
     * 支付失败不影响已提交的订单：返回 FAILED 与错误码，买家可在支付截止前重新支付；支付失败次数要求人机验证时返回 RISK_CHALLENGE_REQUIRED。
     */
    private SubmitOrderView payWithBizCode(PayRequest req, String bizCode) {
        PayableToken token = issue(req.parentOrderNo(), req.userId(), req.amount(), req.payDeadline());
        // 零元单：应付以服务端金额为准，为 0 时不走支付渠道（忽略前端带来的支付方式），内部记“无需支付”后直接进入待发货（变更 iteration-5 #781）
        if (req.amount() != null && req.amount().isZero()) {
            return payZero(req, token, bizCode);
        }
        if (req.paymentMethod() == null || !req.paymentMethod().present()) {
            return failedView(req, token, null, "PAYMENT_METHOD_REQUIRED");
        }
        if (req.paymentMethod().paidInChannel()) {
            return payInChannel(
                    req, token, bizCode, methodOf(req.paymentMethod().methodType()));
        }
        String payNo = null;
        try {
            PaymentMethodType method = methodOf(req.paymentMethod().methodType());
            PaymentApi.PaymentStartView start = startCardPayment(req, token, bizCode, method);
            payNo = start.payNo();
            // 先记支付单号（短事务），便于关单前 tryClose 与订单页查询；即使后续步骤失败也保留
            recordPayNo(req.parentOrderNo(), payNo);
            PaymentApi.PaymentMethodPreviewView preview = preparePaymentMethod(req, start);
            if (preview.captchaRequired()) {
                // 支付失败计数要求人机验证（#848）：不再做风控与确认，返回与渠道支付风控同一错误码，前端按人机验证配置挑战或提示稍后再试
                log.info("payment needs human verification: parent={}", req.parentOrderNo());
                return failedView(req, token, payNo, UserError.RISK_CHALLENGE_REQUIRED.name());
            }
            PaymentApi.PaymentConfirmView confirm = riskAndConfirm(req, start, preview, method);
            return confirmedView(req, token, start, confirm);
        } catch (BizException e) {
            // 订单已提交：支付失败不影响订单，买家可在 pay_deadline 前重新支付
            log.info("payment failed: parent={}, code={}", req.parentOrderNo(), e.code());
            return failedView(req, token, payNo, e.code());
        }
    }

    /** 下单即支付的失败结果：状态 FAILED、无下一步动作，带错误码。 */
    private static SubmitOrderView failedView(PayRequest req, PayableToken token, String payNo, String failCode) {
        return new SubmitOrderView(
                req.parentOrderNo(),
                req.orderNos(),
                req.amount(),
                req.payDeadline(),
                token,
                payNo,
                "FAILED",
                null,
                failCode);
    }

    /** 卡 / PayPal：按应付令牌发起支付（建支付单）。 */
    private PaymentApi.PaymentStartView startCardPayment(
            PayRequest req, PayableToken token, String bizCode, PaymentMethodType method) {
        return start(
                req,
                new PaymentApi.StartPaymentCommand(
                        req.requestId(),
                        token,
                        method,
                        req.paymentMethod().savedMethodId(),
                        req.paymentMethod().savePaymentMethod(),
                        req.clientIp(),
                        req.sessionId(),
                        bizCode,
                        req.paymentMethod().payerOpenId(),
                        req.paymentMethod().clientType(),
                        NO_GOODS_DESCRIPTION));
    }

    private PaymentApi.PaymentStartView start(PayRequest req, PaymentApi.StartPaymentCommand cmd) {
        List<PaymentApi.SellerShare> shares = sellerShares(req.parentOrderNo());
        return shares.isEmpty() ? payment.startPayment(cmd) : payment.startPayment(cmd, shares);
    }

    /** 父单里有平台入驻商家的子单时，每张子单的应付与平台出资的优惠（含赔付券）；没有则为空（iteration-5 #1071）。 */
    public List<PaymentApi.SellerShare> sellerShares(String parentOrderNo) {
        List<TradeOrderRow> subs = orderLines.ordersOf(parentOrderNo);
        if (subs.stream().noneMatch(o -> o.cooperationMode == CooperationMode.MARKETPLACE)) {
            return List.of();
        }
        return subs.stream()
                .map(o -> new PaymentApi.SellerShare(
                        o.orderNo,
                        o.sellerId,
                        Money.of(o.payAmount, SiteContext.currency()),
                        Money.of(platformSubsidy(o.orderNo), SiteContext.currency())))
                .toList();
    }

    private BigDecimal platformSubsidy(String orderNo) {
        return orderLines.detailsOf(orderNo).stream()
                .filter(d -> "PLATFORM".equals(d.bearer) && d.amount.signum() < 0)
                .map(d -> d.amount.negate())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** 短事务回写父单的支付单号。 */
    private void recordPayNo(String parentOrderNo, String payNo) {
        tx.executeWithoutResult(
                st -> sql.setPayNo(parentOrderNo, payNo, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)));
    }

    /** 准备支付方式：取支付方式身份，并按支付失败计数判断是否要求人机验证。 */
    private PaymentApi.PaymentMethodPreviewView preparePaymentMethod(
            PayRequest req, PaymentApi.PaymentStartView start) {
        return payment.preparePaymentMethod(new PaymentApi.PreparePaymentMethodCommand(
                req.userId(),
                start.payNo(),
                start.txnNo(),
                req.paymentMethod().confirmationRef(),
                captchaForPayment(req),
                req.clientIp(),
                req.sessionId()));
    }

    /** 付款风控签发风控票据，再凭票据确认支付。 */
    private PaymentApi.PaymentConfirmView riskAndConfirm(
            PayRequest req,
            PaymentApi.PaymentStartView start,
            PaymentApi.PaymentMethodPreviewView preview,
            PaymentMethodType method) {
        RiskTicketView ticket = paymentRisk.checkPaymentRisk(new CheckPaymentRiskCommand(
                req.userId(),
                req.parentOrderNo(),
                start.txnNo(),
                preview.paymentIdentity(),
                req.clientIp(),
                req.sessionId(),
                req.deviceId(),
                identityType(method)));
        return payment.confirmPayment(new PaymentApi.ConfirmPaymentCommand(
                req.userId(),
                start.payNo(),
                start.txnNo(),
                req.paymentMethod().confirmationRef(),
                ticket.riskTicket(),
                req.clientIp(),
                req.sessionId()));
    }

    /** 按确认结果组装提交结果：需要买家操作时带下一步动作，失败时带失败原因。 */
    private SubmitOrderView confirmedView(
            PayRequest req,
            PayableToken token,
            PaymentApi.PaymentStartView start,
            PaymentApi.PaymentConfirmView confirm) {
        String status = status(confirm.status(), confirm.nextAction());
        return new SubmitOrderView(
                req.parentOrderNo(),
                req.orderNos(),
                req.amount(),
                req.payDeadline(),
                token,
                start.payNo(),
                status,
                "REQUIRES_ACTION".equals(status) && confirm.nextAction() != null
                        ? confirm.nextAction().value()
                        : null,
                confirm.failReason() == null ? null : confirm.failReason().name());
    }

    /**
     * 微信支付（中国站 C3-1c，cn-#31）、支付宝（C3-2，cn-#32）：没有服务端确认，start 即在微信建单并下发调起参数（JSAPI）或二维码（Native），
     * 或签好支付宝收银台的跳转地址，买家此后随时可付；
     * 所以风控在 start 之前按账号评估（与零元单同口径：账号、IP、设备，没有支付方式身份），BLOCK / 未过的 CHALLENGE 不下发。
     * 按卡限购与营销按支付方式身份复核没有口径，不调用。返回 REQUIRES_ACTION 与下一步动作；结果以回调与查单为准，前端轮询支付结果。
     */
    private SubmitOrderView payInChannel(PayRequest req, PayableToken token, String bizCode, PaymentMethodType method) {
        String payNo = null;
        try {
            String verdict = zeroPayRisk(req);
            if (!"ALLOW".equals(verdict)) {
                log.info("{} held by risk: parent={}, verdict={}", method, req.parentOrderNo(), verdict);
                return new SubmitOrderView(
                        req.parentOrderNo(),
                        req.orderNos(),
                        req.amount(),
                        req.payDeadline(),
                        token,
                        null,
                        "FAILED",
                        null,
                        "BLOCK".equals(verdict)
                                ? UserError.RISK_BLOCKED.name()
                                : UserError.RISK_CHALLENGE_REQUIRED.name());
            }
            PaymentApi.PaymentStartView start = start(
                    req,
                    new PaymentApi.StartPaymentCommand(
                            req.requestId(),
                            token,
                            method,
                            null,
                            false,
                            req.clientIp(),
                            req.sessionId(),
                            bizCode,
                            req.paymentMethod().payerOpenId(),
                            req.paymentMethod().clientType(),
                            goodsDescription(req, method)));
            payNo = start.payNo();
            String no = payNo;
            tx.executeWithoutResult(st ->
                    sql.setPayNo(req.parentOrderNo(), no, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)));
            PaymentApi.FrontAction fa = start.frontAction();
            boolean action = fa != null && fa.value() != null && !"NONE".equals(fa.type());
            return new SubmitOrderView(
                    req.parentOrderNo(),
                    req.orderNos(),
                    req.amount(),
                    req.payDeadline(),
                    token,
                    payNo,
                    action ? "REQUIRES_ACTION" : "PROCESSING",
                    action ? fa.value() : null,
                    null,
                    action ? fa.type() : null);
        } catch (BizException e) {
            log.info("{} start failed: parent={}, code={}", method, req.parentOrderNo(), e.code());
            return new SubmitOrderView(
                    req.parentOrderNo(),
                    req.orderNos(),
                    req.amount(),
                    req.payDeadline(),
                    token,
                    payNo,
                    "FAILED",
                    null,
                    e.code());
        }
    }

    /** 微信支付、支付宝下单用的商品描述（cn-#128、cn-#133）；只是展示文案，取不到时返回 null（渠道用缺省文案），不影响付款。 */
    private String goodsDescription(PayRequest req, PaymentMethodType method) {
        if (method != PaymentMethodType.WECHAT_PAY && method != PaymentMethodType.ALIPAY) {
            return null;
        }
        try {
            return GoodsText.ofOrder(orderLines.itemsOf(req.orderNos()));
        } catch (RuntimeException e) {
            log.warn("goods description failed: parent={}, {}", req.parentOrderNo(), e.toString());
            return null;
        }
    }

    /**
     * 零元单的“付款”（变更 iteration-5 #781）：没有支付方式身份，按账号做付款风控 assess(CONFIRM_PAYMENT)（账号、IP、设备；不带支付方式属性），
     * BLOCK 不结算（订单停在待支付，到期关单释放券与库存）；CHALLENGE 须本次带的人机验证令牌校验通过。按卡限购与营销 checkIdentityOnPay
     * 都以支付方式身份为口径，零元单没有，不调用（券的每人限领在领券时已按账号校验，补偿券本就不按支付方式复核）。
     * 通过后 PaymentApi.settleWithoutCharge：支付单 PAID 并发 PaySucceeded，订单推进与卡支付同一监听器（OrderPaymentListener）。
     */
    private SubmitOrderView payZero(PayRequest req, PayableToken token, String bizCode) {
        String payNo = null;
        try {
            String verdict = zeroPayRisk(req);
            if (!"ALLOW".equals(verdict)) {
                log.info("zero-pay order held by risk: parent={}, verdict={}", req.parentOrderNo(), verdict);
                return new SubmitOrderView(
                        req.parentOrderNo(),
                        req.orderNos(),
                        req.amount(),
                        req.payDeadline(),
                        token,
                        null,
                        "FAILED",
                        null,
                        "BLOCK".equals(verdict)
                                ? UserError.RISK_BLOCKED.name()
                                : UserError.RISK_CHALLENGE_REQUIRED.name());
            }
            PaymentApi.PaymentStartView v = payment.settleWithoutCharge(
                    new PaymentApi.SettleZeroCommand(req.requestId(), token, req.clientIp(), req.sessionId(), bizCode));
            payNo = v.payNo();
            String no = payNo;
            tx.executeWithoutResult(st ->
                    sql.setPayNo(req.parentOrderNo(), no, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)));
            return new SubmitOrderView(
                    req.parentOrderNo(),
                    req.orderNos(),
                    req.amount(),
                    req.payDeadline(),
                    token,
                    payNo,
                    "SUCCEEDED",
                    null,
                    null);
        } catch (BizException e) {
            log.info("zero-pay settle failed: parent={}, code={}", req.parentOrderNo(), e.code());
            return new SubmitOrderView(
                    req.parentOrderNo(),
                    req.orderNos(),
                    req.amount(),
                    req.payDeadline(),
                    token,
                    payNo,
                    "FAILED",
                    null,
                    e.code());
        }
    }

    /** 零元单付款风控：ALLOW / CHALLENGE / BLOCK；CHALLENGE 带了经校验的人机验证令牌按 ALLOW。风控不可用放行（与卡支付一致）。 */
    private String zeroPayRisk(PayRequest req) {
        try {
            RiskApi.RiskAssessment a = risk.assess(new RiskApi.RiskAssessRequest(
                    UUID.randomUUID().toString(),
                    RiskApi.RiskScene.CONFIRM_PAYMENT,
                    "BUYER",
                    String.valueOf(req.userId()),
                    null,
                    null,
                    req.clientIp(),
                    req.deviceId(),
                    req.parentOrderNo(),
                    Map.of()));
            if (a == null || a.verdict() == RiskApi.RiskVerdict.ALLOW) {
                return "ALLOW";
            }
            if (a.verdict() == RiskApi.RiskVerdict.CHALLENGE && challengeVerified(req)) {
                return "ALLOW";
            }
            return a.verdict().name();
        } catch (RuntimeException e) {
            log.warn("zero-pay risk assess degraded to ALLOW: parent={}", req.parentOrderNo(), e);
            return "ALLOW";
        }
    }

    /** 本次提交已通过人机验证（提交时校验过），或启用人机验证且带来的令牌经 RiskApi.verifyChallenge 通过。 */
    private boolean challengeVerified(PayRequest req) {
        if (req.captchaVerified()) {
            return true;
        }
        String token = req.captchaToken();
        return token != null
                && !token.isBlank()
                && risk.challengeConfig().provider() != null
                && risk.verifyChallenge("PAY:" + req.parentOrderNo(), token, req.clientIp());
    }

    /**
     * 迭代 2 只有卡：Apple Pay / Google Pay 是卡的钱包形态，一律按 CARD 发起（变更 iteration-2 #61）；迭代 5 切片 5E 追加 PAYPAL
     * （confirmationRef 为已批准的 PayPal 订单号）；中国站 C3-1c 追加 WECHAT_PAY、ALIPAY（Apple Pay / Google Pay 仍按 CARD）。
     */
    static PaymentMethodType methodOf(String type) {
        if ("PAYPAL".equalsIgnoreCase(type)) {
            return PaymentMethodType.PAYPAL;
        }
        if ("WECHAT_PAY".equalsIgnoreCase(type)) {
            return PaymentMethodType.WECHAT_PAY;
        }
        if ("ALIPAY".equalsIgnoreCase(type)) {
            return PaymentMethodType.ALIPAY;
        }
        return PaymentMethodType.CARD;
    }

    /** 风控的支付方式身份类型（RiskApi.ATTR_PAYMENT_TYPE）：PayPal 为 PAYPAL（payer id），其余为 CARD（卡指纹，含钱包）。 */
    static String identityType(PaymentMethodType method) {
        return method == PaymentMethodType.PAYPAL ? "PAYPAL" : "CARD";
    }

    // ---------------------------------------------------------------- PayPal 落单前建单（迭代 5 切片 5E）

    /** 结算页 PayPal 按钮：按本 token 的 CONFIRM 快照应付金额建 PayPal 订单（幂等：会话 + token）。 */
    public CheckoutApi.WalletOrderView createPayPalOrder(CheckoutSession s, String submitToken) {
        if (submitToken == null || !submitToken.equals(s.currentToken())) {
            throw new BizException(TradeError.CHECKOUT_SUBMIT_TOKEN_INVALID);
        }
        CheckoutSnapshot snapshot = store.snapshot(submitToken);
        if (snapshot == null
                || snapshot.payAmount() == null
                || !snapshot.payAmount().isPositive()) {
            throw new BizException(TradeError.CHECKOUT_SUBMIT_TOKEN_INVALID);
        }
        return walletOrder("chk:" + s.sid() + ":" + submitToken, s.userId(), snapshot.payAmount());
    }

    /** 经支付建 PayPal 订单（结算页与重新支付共用）。 */
    public CheckoutApi.WalletOrderView walletOrder(String requestId, long userId, Money amount) {
        PaymentApi.WalletOrderStartView w = payment.createWalletOrder(new PaymentApi.CreateWalletOrderCommand(
                requestId, PaymentMethodType.PAYPAL, userId, amount, null, null));
        return new CheckoutApi.WalletOrderView(w.provider(), w.channelOrderId(), w.approveUrl(), w.amount());
    }

    static String status(TxnStatus s, PaymentApi.FrontAction next) {
        if (s == null) {
            return "PROCESSING";
        }
        return switch (s) {
            case SUCCEEDED -> "SUCCEEDED";
            case FAILED, CANCELED -> "FAILED";
            default -> next != null && next.value() != null ? "REQUIRES_ACTION" : "PROCESSING";
        };
    }

    public PayableToken issue(String parentOrderNo, long userId, Money amount, Instant payDeadline) {
        return signer.signed(new PayableToken(
                parentOrderNo, PayerType.BUYER, userId, amount, "NORMAL", payDeadline, clock.instant(), null));
    }
}
