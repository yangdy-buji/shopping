package com.yuanyuan;

import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.paytoken.PayTokenSigner;
import com.yuanyuan.common.paytoken.PayableToken;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.payment.api.CloseOutcome;
import com.yuanyuan.payment.api.FailReason;
import com.yuanyuan.payment.api.PayOrderStatus;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.TxnStatus;
import com.yuanyuan.pricing.core.AmountComponent;
import com.yuanyuan.pricing.core.AmountDetail;
import com.yuanyuan.pricing.core.PriceContext;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceResult;
import com.yuanyuan.pricing.core.PriceStep;
import com.yuanyuan.pricing.core.PricingEngine;
import com.yuanyuan.pricing.core.PromotionQuote;
import com.yuanyuan.pricing.core.TaxResult;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import com.yuanyuan.user.api.RiskApi;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 迭代 2 切片 4（购物车、结算与下单）依赖但由并行切片实现的 api 的测试替身（通用约定：合并时由协调人删除）：
 * 计价引擎（含最小落账：ITEM_PRICE、营销分摊、运费、运费优惠、税与州规定费用——纯计算步骤归切片 2）、履约运费与预计送达（切片 1）、
 * 营销空实现与优惠码桩、税（切片 2）、支付（切片 3）、风控 RiskApi（用户模块最小风控）。行为可由集成测试调整（公开字段）。
 */
@Configuration(proxyBeanMethods = false)
public class PendingI2StubsTrade {

    // ---------------------------------------------------------------- 计价引擎

    @Bean
    @ConditionalOnMissingBean
    PricingEngine pendingI2PricingEngine(ObjectProvider<PriceStep> steps) {
        return new StubPricingEngine(steps.orderedStream().toList());
    }

    /** 按 order 执行交易的步骤，再做最小落账（切片 2 的纯计算步骤合并后替换）。 */
    public static final class StubPricingEngine implements PricingEngine {
        private final List<PriceStep> steps;

        public StubPricingEngine(List<PriceStep> steps) {
            this.steps = steps.stream().sorted(Comparator.comparingInt(PriceStep::order)).toList();
        }

        @Override
        public PriceResult price(PriceContext ctx) {
            for (PriceStep s : steps) {
                if (s.enabledFor(ctx.mode())) {
                    s.apply(ctx);
                }
            }
            ledger(ctx);
            return ctx.toResult();
        }

        static void ledger(PriceContext ctx) {
            Money zero = Money.zero(ctx.currency());
            for (PriceLine l : ctx.lines()) {
                Money item = l.unitPrice() == null ? zero : l.unitPrice().times(l.quantity().value());
                ctx.addDetail(new AmountDetail(l.lineKey(), null, AmountComponent.ITEM_PRICE, item, null, null, "", null));
            }
            ctx.promotionQuote().ifPresent(q -> {
                for (PromotionQuote.LineAllocation a : q.lineAllocations()) {
                    ctx.addDetail(new AmountDetail(a.lineKey(), null, a.component(), a.amount().negate(), a.bearer(), a.refType(), a.refId(), a.purpose()));
                }
                for (PromotionQuote.GiftLine g : q.giftLines()) {
                    Money v = g.unitValue().times(g.quantity().value());
                    ctx.addDetail(new AmountDetail(g.giftLineKey(), null, AmountComponent.GIFT_PROMO, v.negate(), g.bearer(), "PROMOTION",
                            String.valueOf(g.promotionId()), null));
                }
                for (PromotionQuote.GroupAllocation f : q.freightAllocations()) {
                    ctx.addDetail(new AmountDetail(null, f.groupKey(), AmountComponent.SHIPPING_PROMO, f.amount().negate(), f.bearer(), f.refType(), f.refId(), null));
                }
            });
            ctx.groupFreights().forEach((g, fee) -> ctx.addDetail(new AmountDetail(null, g, AmountComponent.FREIGHT, fee, null, "FREIGHT_TEMPLATE", "", null)));
            ctx.taxResult().ifPresent(t -> {
                t.taxByLine().forEach((k, v) -> ctx.addDetail(new AmountDetail(k, null, AmountComponent.TAX, v, null, "TAX_CALCULATION",
                        calcOf(t, ctx, k), null)));
                for (TaxResult.GroupTax g : t.groups()) {
                    if (g.freightTax() != null && !g.freightTax().isZero()) {
                        ctx.addDetail(new AmountDetail(null, g.groupKey(), AmountComponent.TAX, g.freightTax(), null, "TAX_CALCULATION",
                                g.calculationId() == null ? "" : g.calculationId(), null));
                    }
                    g.regulatoryFees().forEach((code, fee) -> ctx.addDetail(new AmountDetail(null, g.groupKey(), AmountComponent.REGULATORY_FEE, fee,
                            null, "TAX_CALCULATION", code, null)));
                }
            });
        }

        private static String calcOf(TaxResult t, PriceContext ctx, String lineKey) {
            return ctx.groups().stream()
                    .filter(g -> g.lineKeys().contains(lineKey))
                    .findFirst()
                    .flatMap(g -> t.groups().stream().filter(x -> x.groupKey().equals(g.groupKey())).findFirst())
                    .map(x -> x.calculationId() == null ? "" : x.calculationId())
                    .orElse("");
        }
    }

    // ---------------------------------------------------------------- 履约（运费 / 预计送达）

    @Bean
    @ConditionalOnMissingBean
    StubFulfillment pendingI2Fulfillment() {
        return new StubFulfillment();
    }

    /** 运费：STANDARD $5.99 / EXPEDITED $14.99（每个“卖家 + 配送方 + 配送方式”一次）；blockedStates 中的州不可配送。 */
    public static final class StubFulfillment implements FulfillmentApi {
        public volatile Money standard = Money.usd("5.99");
        public volatile Money expedited = Money.usd("14.99");
        public final Set<String> blockedStates = ConcurrentHashMap.newKeySet();
        public final List<FreightQuery> queries = new CopyOnWriteArrayList<>();

        @Override
        public List<FreightQuote> calculateFreight(List<FreightQuery> list) {
            List<FreightQuote> out = new ArrayList<>();
            for (FreightQuery q : list) {
                queries.add(q);
                boolean ok = q.shipToState() == null || !blockedStates.contains(q.shipToState());
                out.add(new FreightQuote(q.queryKey(), q.sellerId(), ok, ok ? ("EXPEDITED".equals(q.serviceLevel()) ? expedited : standard) : null,
                        ok ? null : "This item can't be shipped to " + q.shipToState()));
            }
            return out;
        }

        @Override
        public DeliveryEstimate estimateDelivery(EstimateDeliveryQuery q) {
            LocalDate today = q.orderTime().atZone(ZoneOffset.UTC).toLocalDate();
            int fast = "EXPEDITED".equals(q.serviceLevel()) ? 1 : 3;
            return new DeliveryEstimate(today.plusDays(1), today.plusDays(fast + 1), today.plusDays(fast + 3), true);
        }
    }

    // ---------------------------------------------------------------- 营销（空实现 + 优惠码桩）

    @Bean
    @ConditionalOnMissingBean
    StubPromotion pendingI2Promotion() {
        return new StubPromotion();
    }

    public static final class StubPromotion implements PromotionCalcApi {
        public final List<String> locked = new CopyOnWriteArrayList<>();

        @Override
        public QuoteResult quote(QuoteRequest r) {
            PromoCodeOutcome code = r.promoCode() == null ? null : new PromoCodeOutcome(r.promoCode(), false, "This code isn't valid.");
            return new QuoteResult(List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), null, List.of(), code,
                    Money.zero(), "q-" + r.mode(), "v0");
        }

        @Override
        public QuoteResult lock(LockCommand c) {
            locked.add(c.parentOrderNo());
            return quote(c.request());
        }

        @Override
        public void dropGift(String parentOrderNo, String giftLineKey) {}

        @Override
        public IdentityCheckResult checkIdentityOnPay(String parentOrderNo, String identityHash) {
            return new IdentityCheckResult(true, null, List.of());
        }

        @Override
        public void markUsed(String parentOrderNo) {}

        @Override
        public void release(String parentOrderNo) {}

        @Override
        public UsageStatusView getUsage(String parentOrderNo) {
            return new UsageStatusView(parentOrderNo, locked.contains(parentOrderNo) ? "LOCKED" : "NONE", false);
        }
    }

    // ---------------------------------------------------------------- 税

    @Bean
    @ConditionalOnMissingBean
    StubTax pendingI2Tax() {
        return new StubTax();
    }

    /** 按州税率（默认 7.25%，含运费）逐行计算；estimated 为 true 时模拟引擎不可用降级；记录 quote 与 commit 调用。 */
    public static final class StubTax implements TaxProvider {
        public volatile BigDecimal rate = new BigDecimal("0.0725");
        public volatile boolean estimated;
        public final AtomicLong quotes = new AtomicLong();
        public final List<String> committed = new CopyOnWriteArrayList<>();

        @Override
        public TaxQuote quote(TaxRequest request) {
            quotes.incrementAndGet();
            List<GroupTax> groups = new ArrayList<>();
            for (TaxGroup g : request.groups()) {
                Map<String, Money> byLine = new LinkedHashMap<>();
                for (TaxLine l : g.lines()) {
                    BigDecimal base = l.amount().amount().subtract("GIFT".equals(l.taxCode()) ? l.discount().amount() : BigDecimal.ZERO);
                    byLine.put(l.lineRef(), Money.usd(base.multiply(rate).setScale(2, RoundingMode.HALF_UP)));
                }
                Money freightTax = Money.usd(g.freightAmount().amount().multiply(rate).setScale(2, RoundingMode.HALF_UP));
                groups.add(new GroupTax(g.groupKey(), estimated ? null : "taxcalc_" + g.groupKey() + "_" + quotes.get(), byLine, freightTax,
                        Map.of(), estimated, Instant.now().plusSeconds(86400)));
            }
            return new TaxQuote(groups, estimated, estimated ? "FALLBACK" : "STUB");
        }

        @Override
        public void commit(String calculationId, String orderNo) {
            committed.add(calculationId + "@" + orderNo);
        }

        @Override
        public void reverse(String orderNo, String refundNo, List<TaxReverseLine> lines) {}
    }

    // ---------------------------------------------------------------- 支付

    @Bean
    @ConditionalOnMissingBean
    StubPayment pendingI2Payment(PayTokenSigner signer) {
        return new StubPayment(signer);
    }

    /**
     * 支付替身：确认令牌 tok_success → SUCCEEDED，tok_3ds → 需要 3DS（PROCESSING + CLIENT_SECRET），tok_decline → FAILED。
     * 支付成功事件 PaySucceeded 由测试按需发布（真实实现由 webhook 驱动）。tryClose 返回 closeOutcome（默认 CLOSABLE）。验签 payableToken 与 riskTicket。
     */
    public static final class StubPayment implements PaymentApi {
        private final PayTokenSigner signer;
        public volatile CloseOutcome closeOutcome = CloseOutcome.CLOSABLE;
        public final Map<String, PayOrderView> orders = new ConcurrentHashMap<>();
        public final Map<String, PayableToken> tokens = new ConcurrentHashMap<>();
        public final List<String> closed = new CopyOnWriteArrayList<>();
        private final AtomicLong seq = new AtomicLong();

        public StubPayment(PayTokenSigner signer) {
            this.signer = signer;
        }

        @Override
        public PaymentStartView startPayment(StartPaymentCommand cmd) {
            if (!signer.verify(cmd.payableToken())) {
                throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "bad payable token");
            }
            if (!cmd.payableToken().payDeadline().isAfter(Instant.now())) {
                throw new BizException(CommonError.COMMON_CONFLICT, "deadline exceeded");
            }
            String parent = cmd.payableToken().parentOrderNo();
            tokens.put(parent, cmd.payableToken());
            String payNo = "PAY" + parent;
            String txnNo = "TXN" + seq.incrementAndGet();
            orders.put(parent, new PayOrderView(payNo, parent, PayOrderStatus.WAIT_PAY, cmd.payableToken().amount(), Money.zero(), Money.zero(),
                    null, null, cmd.payableToken().payDeadline(), List.of()));
            return new PaymentStartView(payNo, txnNo, "STRIPE", cmd.payableToken().amount(), cmd.payableToken().payDeadline(), true,
                    new FrontAction("CLIENT_SECRET", "pi_secret"), List.of());
        }

        @Override
        public PaymentMethodPreviewView preparePaymentMethod(PreparePaymentMethodCommand cmd) {
            return new PaymentMethodPreviewView(cmd.txnNo(), "card_fp_" + cmd.confirmationToken(), "visa", "4242", false);
        }

        @Override
        public PaymentConfirmView confirmPayment(ConfirmPaymentCommand cmd) {
            if (!signer.verify(cmd.riskTicket()) || !cmd.txnNo().equals(cmd.riskTicket().txnNo())) {
                throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "bad risk ticket");
            }
            String parent = cmd.riskTicket().parentOrderNo();
            if ("BLOCK".equals(cmd.riskTicket().decision())) {
                record(parent, cmd.txnNo(), TxnStatus.FAILED, FailReason.RISK_BLOCKED);
                return new PaymentConfirmView(cmd.payNo(), cmd.txnNo(), TxnStatus.FAILED, null, FailReason.RISK_BLOCKED, "Payment declined.");
            }
            return switch (cmd.confirmationToken()) {
                case "tok_3ds" -> {
                    record(parent, cmd.txnNo(), TxnStatus.PROCESSING, null);
                    yield new PaymentConfirmView(cmd.payNo(), cmd.txnNo(), TxnStatus.PROCESSING, new FrontAction("CLIENT_SECRET", "pi_3ds_secret"), null, null);
                }
                case "tok_decline" -> {
                    record(parent, cmd.txnNo(), TxnStatus.FAILED, FailReason.CARD_DECLINED);
                    yield new PaymentConfirmView(cmd.payNo(), cmd.txnNo(), TxnStatus.FAILED, null, FailReason.CARD_DECLINED, "Your card was declined.");
                }
                default -> {
                    record(parent, cmd.txnNo(), TxnStatus.SUCCEEDED, null);
                    yield new PaymentConfirmView(cmd.payNo(), cmd.txnNo(), TxnStatus.SUCCEEDED, null, null, null);
                }
            };
        }

        private void record(String parent, String txnNo, TxnStatus status, FailReason reason) {
            PayOrderView o = orders.get(parent);
            if (o == null) {
                return;
            }
            List<TxnView> txns = new ArrayList<>(o.transactions());
            txns.add(new TxnView(txnNo, "STRIPE", com.yuanyuan.payment.api.PaymentMethodType.CARD, status, "visa", "4242", Money.zero(), reason, Instant.now()));
            orders.put(parent, new PayOrderView(o.payNo(), parent, status == TxnStatus.SUCCEEDED ? PayOrderStatus.PAID : o.status(), o.amount(),
                    status == TxnStatus.SUCCEEDED ? o.amount() : o.paidAmount(), o.refundedAmount(), status == TxnStatus.SUCCEEDED ? txnNo : null,
                    status == TxnStatus.SUCCEEDED ? Instant.now() : null, o.expireAt(), txns));
        }

        @Override
        public PayOrderView queryByParentOrder(String parentOrderNo) {
            PayOrderView v = orders.get(parentOrderNo);
            if (v == null) {
                throw new BizException(CommonError.COMMON_NOT_FOUND);
            }
            return v;
        }

        @Override
        public CloseOutcome tryClose(String parentOrderNo, String reason) {
            if (closeOutcome == CloseOutcome.CLOSABLE) {
                closed.add(parentOrderNo);
            }
            return closeOutcome;
        }

        @Override
        public RefundView refund(RefundRequestCommand cmd) {
            throw new UnsupportedOperationException("refund is not stubbed");
        }

        @Override
        public RefundView queryRefund(String refundNo) {
            throw new UnsupportedOperationException("queryRefund is not stubbed");
        }
    }

    // ---------------------------------------------------------------- 风控

    @Bean
    @ConditionalOnMissingBean
    StubRisk pendingI2Risk() {
        return new StubRisk();
    }

    /** 默认 ALLOW；submitVerdict / paymentVerdict 可调；verifyChallenge 只接受 "captcha-ok"。 */
    public static final class StubRisk implements RiskApi {
        public volatile RiskVerdict submitVerdict = RiskVerdict.ALLOW;
        public volatile RiskVerdict paymentVerdict = RiskVerdict.ALLOW;

        @Override
        public RiskAssessment assess(RiskAssessRequest r) {
            RiskVerdict v = r.scene() == RiskScene.CONFIRM_PAYMENT ? paymentVerdict : submitVerdict;
            return new RiskAssessment(v, v == RiskVerdict.ALLOW ? List.of() : List.of("TEST_RULE"), 0, v == RiskVerdict.CHALLENGE ? "TURNSTILE" : null);
        }

        @Override
        public boolean verifyChallenge(String requestId, String challengeToken, String ip) {
            return "captcha-ok".equals(challengeToken);
        }

        @Override
        public IdentityKeys identityKeys(Long buyerId, Long addressId, String deviceId, PaymentIdentity paymentIdentity) {
            return new IdentityKeys(null, null, null, null);
        }

        @Override
        public RefundRiskView refundRisk(long buyerId) {
            return new RefundRiskView(buyerId, "LOW", false, 0, BigDecimal.ZERO);
        }

        @Override
        public boolean isBlocked(BlockType type, String rawValue) {
            return false;
        }
    }
}
