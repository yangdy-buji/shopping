package com.yuanyuan.trade.application.checkout;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.paytoken.PayTokenSigner;
import com.yuanyuan.common.paytoken.RiskTicket;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import com.yuanyuan.trade.api.CheckoutApi.CheckPaymentRiskCommand;
import com.yuanyuan.trade.api.CheckoutApi.RiskTicketView;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.application.limit.PurchaseLimitService;
import com.yuanyuan.trade.application.order.OrderLines;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeJson;
import com.yuanyuan.trade.infrastructure.TradeSqlMapper;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.api.UserError;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;

/** 付款确认前的风控：按支付方式身份限购、用户风控、营销限领，签发 {@link RiskTicket}（专题“防恶意占库存与限购”）。 */
@Service
class CheckoutPaymentRisk {

    private static final Logger log = LoggerFactory.getLogger(CheckoutPaymentRisk.class);

    static final Duration RISK_TICKET_TTL = Duration.ofMinutes(5);

    private final OrderLines orders;
    private final TradeSqlMapper sql;
    private final RiskApi risk;
    private final PromotionCalcApi promotion;
    private final PurchaseLimitService limits;
    private final PayTokenSigner signer;
    private final TransactionTemplate tx;
    private final Clock clock;

    CheckoutPaymentRisk(
            OrderLines orders,
            TradeSqlMapper sql,
            RiskApi risk,
            PromotionCalcApi promotion,
            PurchaseLimitService limits,
            PayTokenSigner signer,
            TransactionTemplate tx,
            Clock clock) {
        this.orders = orders;
        this.sql = sql;
        this.risk = risk;
        this.promotion = promotion;
        this.limits = limits;
        this.signer = signer;
        this.tx = tx;
        this.clock = clock;
    }

    /**
     * 付款确认前：按支付方式身份限购（CARD）、用户风控 assess(CONFIRM_PAYMENT)、营销 checkIdentityOnPay；回填 purchase_record.card_fingerprint 与
     * parent_order.risk_identity.paymentIdentityHash；ALLOW / CHALLENGE / BLOCK 都签发 RiskTicket（5 分钟，绑定父单号、txnNo 与支付方式身份）。
     */
    public RiskTicketView checkPaymentRisk(CheckPaymentRiskCommand cmd) {
        ParentOrderRow p = orders.parent(cmd.parentOrderNo());
        if (p == null || p.userId != cmd.userId()) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
        String decision = "ALLOW";
        String reason = null;
        String message = null;
        Boolean cardOk = tx.execute(st -> limits.checkCard(p.parentOrderNo, cmd.paymentIdentity()));
        if (!Boolean.TRUE.equals(cardOk)) {
            decision = "BLOCK";
            reason = "LIMIT_EXCEEDED_BY_PAYMENT";
            message = "You've reached the purchase limit for an item in this order.";
        }
        if ("ALLOW".equals(decision)) {
            PromotionCalcApi.IdentityCheckResult promo =
                    promotion.checkIdentityOnPay(p.parentOrderNo, cmd.paymentIdentity());
            if (promo != null && !promo.allowed()) {
                decision = "BLOCK";
                reason = promo.reasonCode();
                message = "A promotion in this order can't be used with this payment method.";
            }
        }
        if ("ALLOW".equals(decision)) {
            try {
                RiskApi.RiskAssessment a = risk.assess(new RiskApi.RiskAssessRequest(
                        UUID.randomUUID().toString(),
                        RiskApi.RiskScene.CONFIRM_PAYMENT,
                        "BUYER",
                        String.valueOf(cmd.userId()),
                        null,
                        null,
                        cmd.clientIp(),
                        cmd.deviceId(),
                        cmd.parentOrderNo(),
                        cmd.paymentIdentity() == null
                                ? Map.of()
                                : Map.of(
                                        RiskApi.ATTR_PAYMENT_TYPE,
                                        cmd.paymentIdentityType() == null ? "CARD" : cmd.paymentIdentityType(),
                                        RiskApi.ATTR_PAYMENT_HASH,
                                        cmd.paymentIdentity())));
                if (a != null && a.verdict() != RiskApi.RiskVerdict.ALLOW) {
                    decision = a.verdict().name();
                    reason = a.reasonCodes() == null || a.reasonCodes().isEmpty()
                            ? null
                            : a.reasonCodes().getFirst();
                    message = a.verdict() == RiskApi.RiskVerdict.BLOCK
                            ? UserError.RISK_BLOCKED.defaultMessage()
                            : UserError.RISK_CHALLENGE_REQUIRED.defaultMessage();
                }
            } catch (RuntimeException e) {
                // 风控不可用时放行（fail-open）：不因风控故障阻断已落单订单的支付；支付渠道侧仍有 3DS 等校验
                log.warn("payment risk assess degraded to ALLOW: parent={}", cmd.parentOrderNo(), e);
            }
        }
        if (cmd.paymentIdentity() != null) {
            Map<String, String> identity = new LinkedHashMap<>(
                    TradeJson.read(p.riskIdentity, new TypeReference<Map<String, String>>() {}) == null
                            ? Map.of()
                            : TradeJson.read(p.riskIdentity, new TypeReference<Map<String, String>>() {}));
            identity.put("paymentIdentityHash", cmd.paymentIdentity());
            tx.executeWithoutResult(st -> sql.setRiskIdentity(
                    p.parentOrderNo,
                    TradeJson.write(identity),
                    LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)));
        }
        RiskTicket ticket = signer.signed(new RiskTicket(
                p.parentOrderNo,
                cmd.txnNo(),
                cmd.paymentIdentity(),
                decision,
                reason,
                clock.instant().plus(RISK_TICKET_TTL),
                null));
        return new RiskTicketView(decision, reason, ticket, message);
    }
}
