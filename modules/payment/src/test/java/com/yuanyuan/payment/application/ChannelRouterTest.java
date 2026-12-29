package com.yuanyuan.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.payment.api.PaymentMethodType;
import com.yuanyuan.payment.domain.RouteRule;
import com.yuanyuan.payment.infrastructure.ChannelEventMapper;
import com.yuanyuan.payment.infrastructure.ProviderRouteMapper;
import com.yuanyuan.payment.infrastructure.ProviderRouteMapper.RouteRow;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

/** 渠道路由（迭代 5 切片 5E，变更 iteration-5 #101）：规则解析、命中、就绪过滤、灰度与坏规则容错。 */
class ChannelRouterTest {

    final ProviderRouteMapper routes = mock(ProviderRouteMapper.class);
    final ChannelPaymentApi channels = mock(ChannelPaymentApi.class);
    ChannelRouter router;

    static RouteRow row(long id, String provider, int priority, String conditions) {
        RouteRow r = new RouteRow();
        r.id = id;
        r.provider = provider;
        r.priority = priority;
        r.conditions = conditions;
        return r;
    }

    @BeforeEach
    void setUp() {
        PaySupport s = new PaySupport(
                () -> 1L,
                Clock.fixed(Instant.parse("2026-11-23T10:00:00Z"), ZoneOffset.UTC),
                e -> {},
                mock(ChannelEventMapper.class),
                mock(PlatformTransactionManager.class));
        router = new ChannelRouter(routes, channels, s);
        when(channels.isReady("stripe")).thenReturn(true);
        when(channels.isReady("paypal")).thenReturn(true);
        when(channels.isAccepting("stripe")).thenReturn(true);
        when(channels.isAccepting("paypal")).thenReturn(true);
    }

    /** 熔断打开（变更 iteration-5 #451）：新付款报渠道不可用，收银台仍展示这种支付方式。 */
    @Test
    void openBreakerRejectsNewPaymentsButKeepsTheCashierOption() {
        when(routes.enabled()).thenReturn(List.of());
        when(channels.isAccepting("stripe")).thenReturn(false);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> router.route(PaymentMethodType.CARD, com.yuanyuan.common.Money.usd("10.00"), 1L))
                .extracting(e -> ((com.yuanyuan.common.BizException) e).code())
                .isEqualTo("PAY_CHANNEL_UNAVAILABLE");
        assertThat(router.options(com.yuanyuan.common.Money.usd("10.00"), 1L))
                .extracting(o -> o.provider())
                .contains("stripe");
    }

    @Test
    void routesByMethodAmountAndReadiness() {
        when(routes.enabled())
                .thenReturn(
                        List.of(
                                row(
                                        1,
                                        "stripe",
                                        10,
                                        "{\"methods\":[\"CARD\",\"APPLE_PAY\",\"GOOGLE_PAY\"],\"currencies\":[\"USD\"]}"),
                                row(
                                        2,
                                        "paypal",
                                        10,
                                        "{\"methods\":[\"PAYPAL\"],\"currencies\":[\"USD\"],\"minAmount\":\"0.01\",\"maxAmount\":\"10000.00\"}")));
        assertThat(router.route(PaymentMethodType.CARD, Money.usd("10"), 7)).isEqualTo("stripe");
        assertThat(router.route(PaymentMethodType.PAYPAL, Money.usd("10"), 7)).isEqualTo("paypal");
        assertThatThrownBy(() -> router.route(PaymentMethodType.PAYPAL, Money.usd("10000.01"), 7))
                .isInstanceOf(BizException.class)
                .extracting("code")
                .isEqualTo("PAY_CAPABILITY_UNSUPPORTED");
        assertThat(router.options(Money.usd("10"), 7))
                .extracting(ChannelRouter.Option::method)
                .containsExactly(
                        PaymentMethodType.CARD,
                        PaymentMethodType.APPLE_PAY,
                        PaymentMethodType.GOOGLE_PAY,
                        PaymentMethodType.PAYPAL);

        // 未配置凭证的渠道不展示、不路由：规则命中但渠道未就绪 → 渠道暂不可用（不是“不支持”）
        when(channels.isReady("paypal")).thenReturn(false);
        assertThatThrownBy(() -> router.route(PaymentMethodType.PAYPAL, Money.usd("10"), 7))
                .extracting("code")
                .isEqualTo("PAY_CHANNEL_UNAVAILABLE");
        assertThat(router.options(Money.usd("10"), 7))
                .extracting(ChannelRouter.Option::method)
                .doesNotContain(PaymentMethodType.PAYPAL);
        assertThat(router.providers()).containsExactly("stripe", "paypal");
    }

    /** 银行卡最低扣款 $0.50（变更 iteration-5 #782）：应付 $0.01–$0.49 收银台只给 PayPal，选卡报明确的错误码（路由表与内置默认一致）。 */
    @Test
    void cardMinimumLeavesOnlyPayPalBelowFiftyCents() {
        when(routes.enabled())
                .thenReturn(
                        List.of(
                                row(
                                        1,
                                        "stripe",
                                        10,
                                        "{\"methods\":[\"CARD\",\"APPLE_PAY\",\"GOOGLE_PAY\"],\"currencies\":[\"USD\"],\"minAmount\":\"0.50\"}"),
                                row(
                                        2,
                                        "paypal",
                                        10,
                                        "{\"methods\":[\"PAYPAL\"],\"currencies\":[\"USD\"],\"minAmount\":\"0.01\",\"maxAmount\":\"10000.00\"}")));
        assertCardMinimum();
    }

    @Test
    void builtInDefaultsCarryTheCardMinimum() {
        when(routes.enabled()).thenReturn(List.of());
        assertThat(ChannelRouter.DEFAULTS.getFirst().minAmount()).isEqualByComparingTo("0.50");
        assertCardMinimum();
    }

    private void assertCardMinimum() {
        assertThat(router.options(Money.usd("0.49"), 7))
                .extracting(ChannelRouter.Option::method)
                .containsExactly(PaymentMethodType.PAYPAL);
        assertThat(router.options(Money.usd("0.50"), 7))
                .extracting(ChannelRouter.Option::method)
                .containsExactly(
                        PaymentMethodType.CARD,
                        PaymentMethodType.APPLE_PAY,
                        PaymentMethodType.GOOGLE_PAY,
                        PaymentMethodType.PAYPAL);
        for (PaymentMethodType m :
                List.of(PaymentMethodType.CARD, PaymentMethodType.APPLE_PAY, PaymentMethodType.GOOGLE_PAY)) {
            assertThatThrownBy(() -> router.route(m, Money.usd("0.01"), 7))
                    .extracting("code")
                    .isEqualTo("PAY_AMOUNT_BELOW_CARD_MINIMUM");
        }
        assertThat(router.route(PaymentMethodType.PAYPAL, Money.usd("0.01"), 7)).isEqualTo("paypal");
        assertThat(router.route(PaymentMethodType.CARD, Money.usd("0.50"), 7)).isEqualTo("stripe");
    }

    @Test
    void invalidRulesAreSkippedAndEmptyTableFallsBackToDefaults() {
        when(routes.enabled())
                .thenReturn(List.of(
                        row(1, "paypal", 1, "{\"methods\":[\"BITCOIN\"]}"),
                        row(2, "paypal", 2, "{\"methods\":[\"PAYPAL\"],\"rolloutPercent\":101}")));
        // 两条都无效 → 内置默认
        assertThat(router.rules()).isEqualTo(ChannelRouter.DEFAULTS);
        assertThat(router.route(PaymentMethodType.PAYPAL, Money.usd("1"), 1)).isEqualTo("paypal");
    }

    @Test
    void routesCacheFor30Seconds() {
        when(routes.enabled())
                .thenReturn(List.of(row(1, "stripe", 1, "{\"methods\":[\"CARD\"]}")))
                .thenReturn(List.of());
        router.rules();
        router.rules();
        assertThat(router.rules()).hasSize(1);
    }

    @Test
    void rolloutIsStablePerPayerAndRoughlyProportional() {
        RouteRule r = new RouteRule(9, "paypal", 1, EnumSet.of(PaymentMethodType.PAYPAL), Set.of(), null, null, 30);
        long hits = IntStream.range(0, 10_000)
                .filter(i -> r.matches(PaymentMethodType.PAYPAL, Money.usd("1"), i))
                .count();
        assertThat(hits).isBetween(2500L, 3500L);
        assertThat(r.matches(PaymentMethodType.PAYPAL, Money.usd("1"), 42))
                .isEqualTo(r.matches(PaymentMethodType.PAYPAL, Money.usd("1"), 42));
        assertThat(r.matches(PaymentMethodType.CARD, Money.usd("1"), 42)).isFalse();
        RouteRule all = new RouteRule(9, "paypal", 1, Set.of(), Set.of("USD"), null, null, 100);
        assertThat(all.matches(PaymentMethodType.CARD, null, 1)).isTrue();
    }

    @Test
    void builtInDefaultsOnlyApplyToTheUsdSite() {
        // 内置默认只有美元规则：美国站照旧回落，其他币种的站点没有回落（中国站 cn-#29）
        assertThat(ChannelRouter.defaults("USD")).isEqualTo(ChannelRouter.DEFAULTS);
        assertThat(ChannelRouter.defaults("CNY")).isEmpty();
        assertThat(ChannelRouter.CHECKOUT_METHODS)
                .containsSubsequence(PaymentMethodType.PAYPAL, PaymentMethodType.ALIPAY, PaymentMethodType.WECHAT_PAY);
    }

    /** 入驻商家的订单只走能把钱给到商家的渠道；合单渠道不收平台自己的订单（iteration-5 #1071）。 */
    @Test
    void marketplaceOrdersOnlyUseChannelsThatPaySellers() {
        String usd = "{\"methods\":[\"%s\"],\"currencies\":[\"USD\"]}";
        when(routes.enabled())
                .thenReturn(List.of(
                        row(1, "split", 5, usd.formatted("WECHAT_PAY")),
                        row(2, "direct", 10, usd.formatted("WECHAT_PAY")),
                        row(3, "paypal", 10, usd.formatted("PAYPAL")),
                        row(4, "stripe", 10, usd.formatted("CARD"))));
        for (String p : List.of("split", "direct")) {
            when(channels.isReady(p)).thenReturn(true);
            when(channels.isAccepting(p)).thenReturn(true);
        }
        when(channels.supportsSplitPayment("split")).thenReturn(true);
        when(channels.supportsSellerPayout("stripe")).thenReturn(true);
        Money ten = Money.usd("10");

        assertThat(router.route(PaymentMethodType.WECHAT_PAY, ten, 7)).isEqualTo("direct");
        assertThat(router.route(PaymentMethodType.WECHAT_PAY, ten, 7, true)).isEqualTo("split");
        assertThat(router.route(PaymentMethodType.CARD, ten, 7, true)).isEqualTo("stripe");
        assertThatThrownBy(() -> router.route(PaymentMethodType.PAYPAL, ten, 7, true))
                .extracting("code")
                .isEqualTo("PAY_CAPABILITY_UNSUPPORTED");
        assertThat(router.options(ten, 7, true))
                .extracting(ChannelRouter.Option::provider)
                .containsExactlyInAnyOrder("stripe", "split");
    }
}
