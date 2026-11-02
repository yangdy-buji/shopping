package com.yuanyuan.trade.application.checkout;

import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceResult;
import com.yuanyuan.pricing.core.PriceSnapshot;
import com.yuanyuan.pricing.core.PriceWarning;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.pricing.core.SplitGroup;
import com.yuanyuan.trade.api.ActionPermission;
import com.yuanyuan.trade.api.CheckoutApi.CheckoutResult;
import com.yuanyuan.trade.api.CheckoutApi.CouponOptionView;
import com.yuanyuan.trade.api.CheckoutApi.PriceChange;
import com.yuanyuan.trade.api.CheckoutApi.PromoCodeView;
import com.yuanyuan.trade.api.CheckoutApi.RiskChallenge;
import com.yuanyuan.trade.api.CheckoutApi.SplitGroupView;
import com.yuanyuan.trade.api.PriceBreakdownView;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.application.pricing.PricingService;
import com.yuanyuan.trade.domain.CheckoutSession;
import com.yuanyuan.trade.domain.CheckoutSnapshot;
import com.yuanyuan.trade.domain.TradePriceContext;
import com.yuanyuan.trade.domain.TradePricingFacts;
import com.yuanyuan.trade.domain.TradePricingInput;
import com.yuanyuan.user.api.BuyerApi;
import com.yuanyuan.user.api.RiskApi;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 结算会话的一次计算（CONFIRM / SUBMIT 同一条流水线）：解析收货地址快照 → 计价 → 风控判定（RiskApi.assess SUBMIT_ORDER，带 lowStock）→
 * 组装领域结果 CheckoutResult（分组、金额、警告、变化、可执行操作）→ 签发新的 submitToken 与计价快照。分组键变化时，配送方式由同卖家、同履约类型的
 * 新分组继承并给出 GROUP_CHANGED。
 */
@Component
public class CheckoutCalculator {

    private static final Logger log = LoggerFactory.getLogger(CheckoutCalculator.class);

    private final PricingService pricing;
    private final BuyerApi buyers;
    private final RiskApi risk;
    private final Clock clock;

    CheckoutCalculator(PricingService pricing, BuyerApi buyers, RiskApi risk, Clock clock) {
        this.pricing = pricing;
        this.buyers = buyers;
        this.risk = risk;
        this.clock = clock;
    }

    /**
     * @param input 计算所用的输入（配送方式继承后可能被规范化，见 {@link #normalizedInput}）
     * @param token 本次签发的 submitToken
     */
    public record Calculation(
            CheckoutSession.Input input,
            CheckoutResult result,
            PricingService.Priced priced,
            CheckoutSnapshot snapshot,
            String token,
            ReceiverSnapshot receiver) {

        public CheckoutSession.Input normalizedInput() {
            return input;
        }
    }

    public Calculation compute(
            CheckoutSession s,
            CheckoutSession.Input input,
            PricingMode mode,
            String clientIp,
            TradePricingInput.TaxReuse reuse,
            CheckoutResult previous,
            List<PriceChange> notices,
            long requestSeq,
            long resultVersion) {
        return compute(s, input, mode, clientIp, reuse, previous, notices, requestSeq, resultVersion, null);
    }

    /**
     * @param knownVerdict 本会话已有的风控结论（刷新与操作复用，不重复计频）；为空时调 RiskApi.assess（创建会话与提交，每次新 requestId）
     */
    public Calculation compute(
            CheckoutSession s,
            CheckoutSession.Input input,
            PricingMode mode,
            String clientIp,
            TradePricingInput.TaxReuse reuse,
            CheckoutResult previous,
            List<PriceChange> notices,
            long requestSeq,
            long resultVersion,
            String knownVerdict) {
        ReceiverSnapshot receiver = receiver(s.userId(), input.addressId());
        PricingService.Priced priced = price(s, input, mode, clientIp, reuse, receiver);
        Map<String, String> inherited = inheritShipping(
                input.shippingByGroup(),
                priced.result().groups(),
                priced.context().groups(),
                previous);
        List<PriceChange> changes = new ArrayList<>(notices == null ? List.of() : notices);
        if (!inherited.equals(input.shippingByGroup())) {
            input = input.withShippingMap(inherited);
            priced = price(s, input, mode, clientIp, reuse, receiver);
        }
        RiskApi.RiskAssessment verdict =
                assess(s, input, clientIp, priced.context().facts().lowStock, receiver);
        String token = Hashes.randomToken();
        Instant now = clock.instant();
        CheckoutResult result =
                assemble(s, input, priced, receiver, verdict, token, previous, changes, requestSeq, resultVersion, now);
        CheckoutSnapshot snapshot = new CheckoutSnapshot(
                s.sid(),
                s.userId(),
                resultVersion,
                PriceSnapshot.from(priced.result(), priced.context().facts().taxInputDigest),
                priced.context().facts().taxResultForReuse,
                verdict == null
                        ? RiskApi.RiskVerdict.ALLOW.name()
                        : verdict.verdict().name(),
                now);
        return new Calculation(input, result, priced, snapshot, token, receiver);
    }

    private PricingService.Priced price(
            CheckoutSession s,
            CheckoutSession.Input input,
            PricingMode mode,
            String clientIp,
            TradePricingInput.TaxReuse reuse,
            ReceiverSnapshot receiver) {
        List<PriceLine> lines = new ArrayList<>();
        for (CheckoutSession.LineInput l : input.lines()) {
            lines.add(PricingService.line(l.lineKey(), l.offerId(), l.planId(), l.quantity()));
        }
        TradePricingInput in = new TradePricingInput(
                receiver,
                input.shippingByGroup(),
                input.promoCodes().isEmpty() ? null : input.promoCodes().getLast(),
                s.deviceId(),
                clientIp,
                reuse,
                input.couponMode(),
                input.itemCouponId(),
                input.shippingCouponId());
        return pricing.price(mode, s.userId(), lines, in);
    }

    /** 收货地址快照；地址为空返回空。email 取账号邮箱（变更 #24）。 */
    public ReceiverSnapshot receiver(long userId, Long addressId) {
        if (addressId == null) {
            return null;
        }
        BuyerApi.AddressSnapshot a = buyers.addressForOrder(userId, addressId);
        BuyerApi.BuyerView buyer = buyers.getBuyer(userId);
        BuyerApi.Address d = a.address();
        return new ReceiverSnapshot(
                d.receiverName(),
                d.phone(),
                buyer == null ? null : buyer.email(),
                d.line1(),
                d.line2(),
                d.city(),
                d.region(),
                d.postalCode(),
                d.country() == null ? "US" : d.country(),
                true,
                a.poBox(),
                a.military(),
                a.residential(),
                a.normalizedHash());
    }

    /** 默认地址（创建会话时地址为空）。 */
    public Long defaultAddress(long userId) {
        return buyers.listAddresses(userId).stream()
                .filter(BuyerApi.AddressView::isDefault)
                .map(BuyerApi.AddressView::id)
                .findFirst()
                .orElse(null);
    }

    private RiskApi.RiskAssessment assess(
            CheckoutSession s, CheckoutSession.Input input, String ip, boolean lowStock, ReceiverSnapshot receiver) {
        try {
            return risk.assess(new RiskApi.RiskAssessRequest(
                    java.util.UUID.randomUUID().toString(),
                    RiskApi.RiskScene.SUBMIT_ORDER,
                    "BUYER",
                    String.valueOf(s.userId()),
                    receiver == null ? null : receiver.email(),
                    input.addressId(),
                    ip,
                    s.deviceId(),
                    s.sid(),
                    Map.of(RiskApi.ATTR_LOW_STOCK, String.valueOf(lowStock))));
        } catch (RuntimeException e) {
            // 风控超时或不可用按 ALLOW 降级并告警（RiskApi 契约）
            log.warn(
                    "risk assess degraded to ALLOW: sid={}, error={}",
                    s.sid(),
                    e.getClass().getSimpleName());
            return null;
        }
    }

    /** 已不存在的分组键上的配送方式，由同卖家、同履约类型的新分组继承。 */
    static Map<String, String> inheritShipping(
            Map<String, String> chosen,
            List<PriceResult.GroupResult> groupResults,
            List<SplitGroup> groups,
            CheckoutResult previous) {
        Map<String, String> next = new LinkedHashMap<>();
        Set<String> current = new java.util.HashSet<>();
        groups.forEach(g -> current.add(g.groupKey()));
        for (Map.Entry<String, String> e : chosen.entrySet()) {
            if (current.contains(e.getKey())) {
                next.put(e.getKey(), e.getValue());
                continue;
            }
            if (previous == null) {
                continue;
            }
            SplitGroupView old = previous.groups().stream()
                    .filter(g -> g.groupKey().equals(e.getKey()))
                    .findFirst()
                    .orElse(null);
            if (old == null) {
                continue;
            }
            for (SplitGroup g : groups) {
                if (g.sellerId() == old.sellerId()
                        && Objects.equals(g.fulfillmentType(), old.fulfillmentType())
                        && !chosen.containsKey(g.groupKey())) {
                    next.putIfAbsent(g.groupKey(), e.getValue());
                }
            }
        }
        return next;
    }

    // ---------------------------------------------------------------- 组装

    private CheckoutResult assemble(
            CheckoutSession s,
            CheckoutSession.Input input,
            PricingService.Priced priced,
            ReceiverSnapshot receiver,
            RiskApi.RiskAssessment verdict,
            String token,
            CheckoutResult previous,
            List<PriceChange> changes,
            long requestSeq,
            long resultVersion,
            Instant now) {
        PriceResult r = priced.result();
        TradePriceContext ctx = priced.context();
        TradePricingFacts facts = ctx.facts();
        List<PriceWarning> warnings = CheckoutViews.warnings(r, ctx, receiver, verdict);
        List<ActionPermission> actions = new ArrayList<>();
        List<SplitGroupView> groups = CheckoutViews.groups(input, r, ctx, actions);
        List<CouponOptionView> couponOptions = CheckoutViews.couponOptions(facts.quoteResult);
        CheckoutViews.sessionActions(input, couponOptions, actions);
        PriceBreakdownView price = CheckoutViews.breakdown(r, ctx);
        List<PromoCodeView> promoCodes = CheckoutViews.promoCodes(input, facts);
        changes.addAll(CheckoutViews.diff(previous, groups, price));
        RiskChallenge challenge = verdict != null
                        && verdict.verdict() == RiskApi.RiskVerdict.CHALLENGE
                        && verdict.challengeProvider() != null
                ? new RiskChallenge(verdict.challengeProvider(), null)
                : null;
        return new CheckoutResult(
                s.sid(),
                s.source(),
                resultVersion,
                now.plus(CheckoutStore.SESSION_TTL),
                token,
                input.addressId(),
                receiver,
                groups,
                price,
                couponOptions,
                promoCodes,
                warnings,
                challenge,
                requestSeq,
                changes,
                actions);
    }
}
