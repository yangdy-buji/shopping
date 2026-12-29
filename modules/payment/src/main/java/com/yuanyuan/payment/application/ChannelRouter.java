package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.CardMinimum;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.payment.api.PaymentError;
import com.yuanyuan.payment.api.PaymentMethodType;
import com.yuanyuan.payment.domain.RouteRule;
import com.yuanyuan.payment.infrastructure.ProviderRouteMapper;
import com.yuanyuan.payment.infrastructure.ProviderRouteMapper.RouteRow;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 渠道路由（设计 08-支付“注册与路由”；迭代 5 切片 5E，变更 iteration-5 #101）：按 provider_route 的启用规则（priority 升序）选第一条命中
 * 且渠道就绪（密钥已配置）的 provider。规则本地缓存 30 秒（改规则后最多 30 秒生效）。收银台展示的支付方式也来自这里。
 * 规则表为空或读取失败时退回内置默认（卡类 → stripe、PAYPAL → paypal），不让路由表故障阻断收款；内置默认只有美元规则，
 * 只在站点币种为美元时使用，其他币种的站点没有回落（无启用规则即报不支持，中国站 cn-#7、cn-#29）。
 * 卡类最低 $0.50（变更 iteration-5 #782）：应付 $0.01–$0.49 时收银台不给卡，选卡路由报 PAY_AMOUNT_BELOW_CARD_MINIMUM。
 */
@Component
class ChannelRouter {

    private static final Logger log = LoggerFactory.getLogger(ChannelRouter.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    static final Duration CACHE_TTL = Duration.ofSeconds(30);

    /** 收银台展示顺序（中国站支付宝排在微信支付前）。 */
    static final List<PaymentMethodType> CHECKOUT_METHODS = List.of(
            PaymentMethodType.CARD,
            PaymentMethodType.APPLE_PAY,
            PaymentMethodType.GOOGLE_PAY,
            PaymentMethodType.PAYPAL,
            PaymentMethodType.ALIPAY,
            PaymentMethodType.WECHAT_PAY);

    static final List<RouteRule> DEFAULTS = List.of(
            new RouteRule(
                    -1,
                    "stripe",
                    10,
                    EnumSet.of(PaymentMethodType.CARD, PaymentMethodType.APPLE_PAY, PaymentMethodType.GOOGLE_PAY),
                    Set.of("USD"),
                    // 银行卡最低扣款 $0.50（变更 iteration-5 #782），与 provider_route id 1 一致
                    CardMinimum.USD.amount(),
                    null,
                    100),
            new RouteRule(-2, "paypal", 10, EnumSet.of(PaymentMethodType.PAYPAL), Set.of("USD"), null, null, 100));

    private final ProviderRouteMapper routes;
    private final ChannelPaymentApi channels;
    private final PaySupport s;

    private volatile List<RouteRule> cached;
    private volatile Instant cachedAt = Instant.EPOCH;

    ChannelRouter(ProviderRouteMapper routes, ChannelPaymentApi channels, PaySupport s) {
        this.routes = routes;
        this.channels = channels;
        this.s = s;
    }

    /**
     * 选 provider。没有任何规则命中（支付方式 / 金额不在范围）抛 PAY_CAPABILITY_UNSUPPORTED；有规则命中但渠道都未就绪（密钥未配置）
     * 抛 PAY_CHANNEL_UNAVAILABLE（与迭代 2 未配置 Stripe key 时的语义一致：渠道暂不可用，不是不支持）。
     * 选中的渠道熔断打开时同样抛 PAY_CHANNEL_UNAVAILABLE（变更 iteration-5 #450）：还没建本地支付单就告诉买家稍后再试。
     * 收银台展示（{@link #options}）不看熔断：打开只持续几十秒，支付方式不该忽隐忽现。
     */
    String route(PaymentMethodType method, Money amount, long payerId) {
        return route(method, amount, payerId, false);
    }

    /** @param marketplace 平台入驻商家的订单：只选能把货款给到商家的渠道（iteration-5 #1071） */
    String route(PaymentMethodType method, Money amount, long payerId, boolean marketplace) {
        Optional<String> p = find(method, amount, payerId, marketplace);
        if (p.isPresent()) {
            if (!channels.isAccepting(p.get())) {
                throw new BizException(PaymentError.PAY_CHANNEL_UNAVAILABLE);
            }
            return p.get();
        }
        if (marketplace && find(method, amount, payerId).isPresent()) {
            // 这种方式本身可用，只是付不了入驻商家的订单
            throw new BizException(PaymentError.PAY_CAPABILITY_UNSUPPORTED);
        }
        boolean matched = rules().stream().anyMatch(r -> r.matches(method, amount, payerId));
        if (!matched && belowRuleMinimum(method, amount, payerId)) {
            // 卡类低于规则下限（银行卡最低扣款）：明确提示改用 PayPal，而不是“不支持该操作”（变更 iteration-5 #782）
            throw new BizException(PaymentError.PAY_AMOUNT_BELOW_CARD_MINIMUM);
        }
        throw new BizException(
                matched ? PaymentError.PAY_CHANNEL_UNAVAILABLE : PaymentError.PAY_CAPABILITY_UNSUPPORTED);
    }

    /** 卡类支付方式只因金额低于某条适用规则的 minAmount 而没有命中。 */
    private boolean belowRuleMinimum(PaymentMethodType method, Money amount, long payerId) {
        if (amount == null || !CARD_METHODS.contains(method)) {
            return false;
        }
        return rules().stream()
                .anyMatch(r -> r.minAmount() != null
                        && amount.amount().compareTo(r.minAmount()) < 0
                        && r.matches(method, null, payerId));
    }

    /** 卡类（Apple Pay / Google Pay 是卡的形态），受银行卡最低扣款约束。 */
    static final Set<PaymentMethodType> CARD_METHODS =
            EnumSet.of(PaymentMethodType.CARD, PaymentMethodType.APPLE_PAY, PaymentMethodType.GOOGLE_PAY);

    Optional<String> find(PaymentMethodType method, Money amount, long payerId) {
        return find(method, amount, payerId, false);
    }

    private Optional<String> find(PaymentMethodType method, Money amount, long payerId, boolean marketplace) {
        for (RouteRule r : rules()) {
            if (r.matches(method, amount, payerId)
                    && channels.isReady(r.provider())
                    && fits(r.provider(), marketplace)) {
                return Optional.of(r.provider());
            }
        }
        return Optional.empty();
    }

    /** 合单分账渠道只收入驻商家的订单；入驻商家的订单只走合单分账，或收款后能转账给商家的渠道。 */
    private boolean fits(String provider, boolean marketplace) {
        boolean split = channels.supportsSplitPayment(provider);
        return marketplace ? split || channels.supportsSellerPayout(provider) : !split;
    }

    /** 收银台可展示的支付方式（按 {@link #CHECKOUT_METHODS} 顺序），每种给出路由到的 provider。 */
    List<Option> options(Money amount, long payerId) {
        return options(amount, payerId, false);
    }

    List<Option> options(Money amount, long payerId, boolean marketplace) {
        List<Option> out = new ArrayList<>();
        for (PaymentMethodType m : CHECKOUT_METHODS) {
            find(m, amount, payerId, marketplace).ifPresent(p -> out.add(new Option(m, p)));
        }
        return out;
    }

    /** 启用规则里出现过的 provider（补拉、对账遍历用；规则为空时为内置默认）。 */
    Set<String> providers() {
        Set<String> out = new LinkedHashSet<>();
        for (RouteRule r : rules()) {
            out.add(r.provider());
        }
        return out;
    }

    record Option(PaymentMethodType method, String provider) {}

    List<RouteRule> rules() {
        Instant now = s.now();
        List<RouteRule> c = cached;
        if (c != null && now.isBefore(cachedAt.plus(CACHE_TTL))) {
            return c;
        }
        List<RouteRule> loaded;
        try {
            loaded = routes.enabled().stream()
                    .map(ChannelRouter::parse)
                    .flatMap(Optional::stream)
                    .toList();
        } catch (RuntimeException e) {
            log.error("provider_route unreadable, using {} rules", c != null ? "cached" : "built-in default", e);
            loaded = c != null ? c : defaults();
        }
        if (loaded.isEmpty()) {
            loaded = defaults();
        }
        cached = loaded;
        cachedAt = now;
        return loaded;
    }

    /** 内置默认中币种含站点币种的规则（美国站为全部；其他币种的站点为空，不回落）。 */
    static List<RouteRule> defaults() {
        return defaults(SiteContext.currencyCode());
    }

    static List<RouteRule> defaults(String siteCurrency) {
        return DEFAULTS.stream()
                .filter(r -> r.currencies().contains(siteCurrency))
                .toList();
    }

    /** 解析一行；条件不合法的规则跳过并记错误日志（一条坏规则不影响其余渠道）。 */
    static Optional<RouteRule> parse(RouteRow row) {
        try {
            JsonNode c = JSON.readTree(row.conditions == null ? "{}" : row.conditions);
            Set<PaymentMethodType> methods = EnumSet.noneOf(PaymentMethodType.class);
            for (JsonNode m : c.path("methods")) {
                PaymentMethodType t = PaymentMethodType.valueOf(m.asString());
                // NONE 是内部“无需支付”，不经渠道路由（变更 iteration-5 #781）
                if (t != PaymentMethodType.NONE) {
                    methods.add(t);
                }
            }
            Set<String> currencies = new HashSet<>();
            for (JsonNode cur : c.path("currencies")) {
                currencies.add(cur.asString());
            }
            int rollout = c.path("rolloutPercent").isMissingNode()
                    ? 100
                    : c.path("rolloutPercent").asInt();
            if (rollout < 0 || rollout > 100) {
                throw new IllegalArgumentException("rolloutPercent out of range");
            }
            return Optional.of(new RouteRule(
                    row.id,
                    row.provider,
                    row.priority == null ? 100 : row.priority,
                    methods,
                    Set.copyOf(currencies),
                    decimal(c, "minAmount"),
                    decimal(c, "maxAmount"),
                    rollout));
        } catch (RuntimeException e) {
            log.error("provider_route {} ignored: invalid conditions ({})", row.id, e.getMessage());
            return Optional.empty();
        }
    }

    private static BigDecimal decimal(JsonNode c, String field) {
        JsonNode n = c.path(field);
        return n.isMissingNode() || n.isNull() ? null : new BigDecimal(n.asString());
    }
}
