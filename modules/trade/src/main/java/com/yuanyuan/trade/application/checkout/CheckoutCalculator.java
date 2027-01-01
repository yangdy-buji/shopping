package com.yuanyuan.trade.application.checkout;

import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.fulfillment.api.PickupApi;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceResult;
import com.yuanyuan.pricing.core.PriceSnapshot;
import com.yuanyuan.pricing.core.PriceWarning;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.pricing.core.SplitGroup;
import com.yuanyuan.trade.api.ActionPermission;
import com.yuanyuan.trade.api.CheckoutAction;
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
 *
 * <p>调用方：CheckoutService（createSession / getSession / applyActions，CONFIRM）与 CheckoutApplicationService（submit 时 SUBMIT、
 * 换仓后 CONFIRM）。本类不写 Redis、不开事务——保存会话、结果与快照由调用方完成；外部调用有用户（地址、买家）、风控 assess
 * 与计价流水线中的商品 / 库存预演 / 营销试算 / 履约运费 / 税务，均为只读试算。
 *
 * <p>产出的 {@link CheckoutSnapshot}（计价快照，键 = submitToken，10 分钟）记录本次各金额组件、价格版本、营销 quoteId 与活动版本、
 * 税务摘要与结果、风控结论；它只用于提交时比对与排查，订单金额始终以 SUBMIT 重算为准（专题 04 §4.2）。
 */
@Component
public class CheckoutCalculator {

    public static final String EXT_ATTR_DROPPED = "EXT_ATTR_DROPPED";

    private static final Logger log = LoggerFactory.getLogger(CheckoutCalculator.class);

    private final PricingService pricing;
    private final BuyerApi buyers;
    private final RiskApi risk;
    private final Clock clock;
    private final CheckoutServices checkoutServices;
    private final PickupApi pickups;

    private final com.yuanyuan.config.api.ExtDefinitionQueryApi extDefinitions;

    CheckoutCalculator(
            PricingService pricing,
            BuyerApi buyers,
            RiskApi risk,
            Clock clock,
            CheckoutServices checkoutServices,
            com.yuanyuan.config.api.ExtDefinitionQueryApi extDefinitions,
            PickupApi pickups) {
        this.pickups = pickups;
        this.extDefinitions = extDefinitions;
        this.checkoutServices = checkoutServices;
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
     * 一次完整计算。步骤：地址快照 → 计价 → 配送方式继承（分组键变了时用同卖家、同履约类型的新分组继承旧选择，有变化则再计价一次）→
     * 风控 → 组装结果 → 新 submitToken 与快照。
     *
     * @param reuse 上次快照的税务摘要与结果（摘要一致时 TaxStep 复用，不调外部税务引擎）
     * @param previous 上次结果（生成 changes 变化提示、配送方式继承）
     * @param notices 处理器产生的提示（如数量被截断），并入 changes
     * @param resultVersion 结果携带的会话版本（快照也记这个版本）
     * @param knownVerdict 本会话已有的风控结论（刷新与操作复用，不重复计频，变更 iteration-2 #92）；为空时调 RiskApi.assess
     *     （创建会话与提交，每次新 requestId）。收货地址变了（地址是风控名单维度）时不复用，重新判定（iteration-4 #282）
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
        ReceiverSnapshot receiver = input.activePickup() == null
                ? receiver(s.userId(), input.addressId())
                : pickupReceiver(s.userId(), input);
        PricingService.Priced priced = price(s, input, mode, clientIp, reuse, receiver);
        Map<String, String> inherited = inheritShipping(
                input.shippingByGroup(),
                priced.result().groups(),
                priced.context().groups(),
                previous);
        List<PriceChange> changes = new ArrayList<>(notices == null ? List.of() : notices);
        // 定义已废弃的买家属性（变更 iteration-5 #488）：只告诉买家一次并从会话移除，不影响金额
        CheckoutSession.Input stripped =
                dropRetiredAttrs(input, priced.context().facts().offers, changes);
        input = stripped;
        // 分组键由“卖家 + 履约类型 + 配送方 + 仓”决定，换地址、改数量都可能让预演仓变化、分组键变化；
        // 继承后的配送方式与计价时用的不同，必须按继承结果重算运费与税，所以这里会第二次计价
        if (!inherited.equals(input.shippingByGroup())) {
            input = input.withShippingMap(inherited);
            priced = price(s, input, mode, clientIp, reuse, receiver);
        }
        // 子单参数（配送备注等）按与配送方式相同的规则继承；不影响金额，不需要重算（iteration-4 #283）
        Map<String, Map<String, String>> attrs =
                inheritByGroup(input.groupAttrs(), priced.context().groups(), previous);
        if (!attrs.equals(input.groupAttrs())) {
            input = input.withAttrs(input.orderAttrs(), attrs);
        }
        RiskApi.RiskAssessment verdict = reusable(knownVerdict, previous, input)
                ? known(knownVerdict, previous)
                : assess(s, input, clientIp, priced.context().facts().lowStock, receiver);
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
        CheckoutServices.Views services = checkoutServices.views(input, receiver);
        result = result.withServices(services.options(), services.pickers());
        result = result.withFulfillModes(
                CheckoutViews.pickup(
                        priced.context().facts().pickup,
                        !priced.context().facts().pickupOnlyLines.isEmpty(),
                        input,
                        receiver,
                        result.price()),
                CheckoutViews.instant(priced.context().facts().instant));
        return new Calculation(input, result, priced, snapshot, token, receiver);
    }

    /** 行上定义已不可写的买家属性：从输入移除，每行一条 EXT_ATTR_DROPPED。必选缺失、取值非法由 OrderSubmitCheckExt 阻断，不在这里。 */
    private CheckoutSession.Input dropRetiredAttrs(
            CheckoutSession.Input input,
            Map<Long, com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView> offers,
            List<PriceChange> changes) {
        var defs = extDefinitions.all();
        List<CheckoutSession.LineInput> lines = new ArrayList<>();
        boolean any = false;
        for (CheckoutSession.LineInput l : input.lines()) {
            var o = offers.get(l.offerId());
            List<String> dropped = o == null || l.extAttrs() == null
                    ? List.of()
                    : com.yuanyuan.trade.domain.LineAttrs.check(defs, o, l.extAttrs())
                            .dropped();
            if (dropped.isEmpty()) {
                lines.add(l);
                continue;
            }
            any = true;
            Map<String, String> kept = new java.util.TreeMap<>(l.extAttrs());
            dropped.forEach(kept::remove);
            lines.add(l.withExtAttrs(kept));
            changes.add(PriceChange.keyed(
                    EXT_ATTR_DROPPED,
                    l.lineKey(),
                    com.yuanyuan.common.i18n.MessageText.of("price.change.EXT_ATTR_DROPPED"),
                    null));
        }
        return any ? input.withLines(lines) : input;
    }

    /** 会话输入 → 计价输入：每行只给行键、offer、方案与数量，其余由流水线补全；优惠码一次只用最后添加的一个。 */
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
                input.shippingCouponId(),
                servicesByLine(input),
                input.holds().keySet(),
                input.activePickup(),
                instantTarget(s.userId(), input, receiver));
        return pricing.price(mode, s.userId(), lines, in);
    }

    /** 即时配送只看买家自己的收货地址；选了自提时 receiver 是门店，要另取地址。美国站没有即时配送。 */
    private TradePricingInput.InstantTarget instantTarget(
            long userId, CheckoutSession.Input input, ReceiverSnapshot receiver) {
        if (!SiteContext.chinaSite()) {
            return null;
        }
        ReceiverSnapshot to = input.activePickup() == null ? receiver : receiver(userId, input.addressId());
        return new TradePricingInput.InstantTarget(
                input.instantChosen(),
                to != null,
                to == null ? null : to.longitude(),
                to == null ? null : to.latitude());
    }

    private static Map<String, List<Long>> servicesByLine(CheckoutSession.Input input) {
        Map<String, List<Long>> out = new LinkedHashMap<>();
        input.lines().forEach(l -> out.put(l.lineKey(), l.services()));
        return out;
    }

    /**
     * 收货地址快照；地址为空返回空。email 取账号邮箱（变更 #24）。
     * addressForOrder 同时校验地址属于该用户，并给出 PO Box / 军邮 / 住宅分类与归一化哈希（配送限制、限购地址维度用）。
     * 快照含个人信息，ReceiverSnapshot.toString 已掩码，不得直接写日志。
     */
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
                d.country() == null ? SiteContext.country() : d.country(),
                true,
                a.poBox(),
                a.military(),
                a.residential(),
                a.normalizedHash(),
                d.district(),
                d.regionCode(),
                d.longitude(),
                d.latitude());
    }

    /**
     * 自提单的收货快照：取货人 + 门店地址（cn-#144），计税、落单与履约照常用它。没填取货人时取当前收货地址的姓名和手机号。
     * 地址哈希为空：它用来识别“同一收货地址”的限购与占单，所有自提单的地址都是门店，不能算成同一个买家。
     */
    private ReceiverSnapshot pickupReceiver(long userId, CheckoutSession.Input input) {
        CheckoutSession.PickupChoice c = input.activePickup();
        PickupApi.PickupStore store = pickups.stores(c.sellerId(), clock.instant()).stream()
                .filter(x -> x.storeId() == c.storeId())
                .findFirst()
                .orElse(null);
        if (store == null) {
            return null;
        }
        String name = c.name();
        String phone = c.phone();
        if ((name == null || phone == null) && input.addressId() != null) {
            BuyerApi.Address d =
                    buyers.addressForOrder(userId, input.addressId()).address();
            name = name == null ? d.receiverName() : name;
            phone = phone == null ? d.phone() : phone;
        }
        BuyerApi.BuyerView buyer = buyers.getBuyer(userId);
        return new ReceiverSnapshot(
                name,
                phone,
                buyer == null ? null : buyer.email(),
                store.line1(),
                null,
                store.city(),
                store.state(),
                store.zip(),
                SiteContext.country(),
                true,
                false,
                false,
                false,
                null,
                store.district(),
                store.regionCode());
    }

    /** 默认地址（创建会话时地址为空）。 */
    public Long defaultAddress(long userId) {
        return buyers.listAddresses(userId).stream()
                .filter(BuyerApi.AddressView::isDefault)
                .map(BuyerApi.AddressView::id)
                .findFirst()
                .orElse(null);
    }

    /** 会话已有结论且收货地址未变时复用（刷新、改数量、换配送方式等重算不是新的业务尝试）。 */
    static boolean reusable(String knownVerdict, CheckoutResult previous, CheckoutSession.Input input) {
        return knownVerdict != null && previous != null && Objects.equals(previous.addressId(), input.addressId());
    }

    /** 由会话快照里的结论还原判定结果；CHALLENGE 沿用上次结果中的挑战方式。 */
    static RiskApi.RiskAssessment known(String verdict, CheckoutResult previous) {
        RiskApi.RiskVerdict v = RiskApi.RiskVerdict.valueOf(verdict);
        String provider = v == RiskApi.RiskVerdict.CHALLENGE && previous != null && previous.riskChallenge() != null
                ? previous.riskChallenge().type()
                : null;
        return new RiskApi.RiskAssessment(v, List.of(), 0, provider);
    }

    /** 下单场景风控（SUBMIT_ORDER），带选仓预演的 lowStock（库存紧张时收紧）；不可用返回 null，按 ALLOW 处理。 */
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

    /**
     * 已不存在的分组键上的配送方式，由同卖家、同履约类型的新分组继承（买家选了 EXPEDITED 后换地址，不应被悄悄改回 STANDARD）。
     * 仍存在的分组保留原选择；新分组已有选择的不覆盖；没有上次结果时丢弃失效键（按默认 STANDARD）。
     */
    static Map<String, String> inheritShipping(
            Map<String, String> chosen,
            List<PriceResult.GroupResult> groupResults,
            List<SplitGroup> groups,
            CheckoutResult previous) {
        return inheritByGroup(chosen, groups, previous);
    }

    /**
     * 按分组键保存的买家选择（配送方式、子单参数）在分组键变化后的继承：仍存在的分组保留；已不存在的旧键由同卖家、同履约类型、
     * 尚无选择的新分组继承（可能有多个新分组，各继承一份）；没有上次结果时丢弃失效键。
     */
    static <V> Map<String, V> inheritByGroup(Map<String, V> chosen, List<SplitGroup> groups, CheckoutResult previous) {
        Map<String, V> next = new LinkedHashMap<>();
        Set<String> current = new java.util.HashSet<>();
        groups.forEach(g -> current.add(g.groupKey()));
        for (Map.Entry<String, V> e : chosen.entrySet()) {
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

    private static String mode(CheckoutSession.Input input) {
        if (input.activePickup() != null) {
            return CheckoutAction.SetFulfillMode.PICKUP;
        }
        return input.instantChosen() ? CheckoutAction.SetFulfillMode.INSTANT : CheckoutAction.SetFulfillMode.DELIVERY;
    }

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
        var defs = extDefinitions.all();
        List<PriceWarning> warnings = CheckoutViews.warnings(r, ctx, receiver, verdict, input, defs);
        List<ActionPermission> actions = new ArrayList<>();
        List<SplitGroupView> groups = CheckoutViews.groups(input, r, ctx, actions, defs);
        List<CouponOptionView> couponOptions = CheckoutViews.couponOptions(facts.quoteResult);
        CheckoutViews.sessionActions(input, couponOptions, actions);
        CheckoutViews.fulfillModeActions(facts.pickup, facts.instant, !facts.pickupOnlyLines.isEmpty(), actions);
        PriceBreakdownView price = CheckoutViews.breakdown(r, ctx);
        List<PromoCodeView> promoCodes = CheckoutViews.promoCodes(input, facts);
        // 买家自己切换配送方式：分组与运费跟着变是预期结果，不当作“变化”提示
        if (previous == null || previous.selectedMode().equals(mode(input))) {
            changes.addAll(CheckoutViews.diff(previous, groups, price));
        }
        RiskChallenge challenge = verdict != null
                        && verdict.verdict() == RiskApi.RiskVerdict.CHALLENGE
                        && verdict.challengeProvider() != null
                ? new RiskChallenge(
                        verdict.challengeProvider(), risk.challengeConfig().siteKey())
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
