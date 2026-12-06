package com.yuanyuan.channel.tax.application;

import static com.yuanyuan.channel.tax.TaxFixtures.DENVER;
import static com.yuanyuan.channel.tax.TaxFixtures.caGroup;
import static com.yuanyuan.channel.tax.TaxFixtures.njGroup;
import static com.yuanyuan.channel.tax.TaxFixtures.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.tax.api.TaxError;
import com.yuanyuan.channel.tax.api.TaxProvider.GroupTax;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxAddress;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxQuote;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxReverseLine;
import com.yuanyuan.channel.tax.infrastructure.TaxReversalMapper;
import com.yuanyuan.channel.tax.infrastructure.TaxReversalRow;
import com.yuanyuan.channel.tax.infrastructure.TaxTransactionMapper;
import com.yuanyuan.channel.tax.infrastructure.TaxTransactionRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.SysConfig;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 选择逻辑（Stripe / 降级 / 混合）、费用合并，以及提交与冲回的幂等分支（数据库与 Stripe 用替身；真实表与 stripe-mock 见 app 集成测试）。 */
class TaxProviderServiceTest {

    final Map<String, String> config = new HashMap<>();
    final SysConfig sysConfig = key -> Optional.ofNullable(config.get(key));
    final AtomicBoolean stripeFlag = new AtomicBoolean(true);
    final TaxEngine stripe = mock(TaxEngine.class);
    final TaxTransactionMapper txns = mock(TaxTransactionMapper.class);
    final TaxReversalMapper reversals = mock(TaxReversalMapper.class);
    final AtomicLong ids = new AtomicLong(1);
    final JsonMapper json = JsonMapper.builder().build();
    TaxProviderService service;

    @BeforeEach
    void setUp() {
        config.put(TaxSettings.RATES, "{\"CO\":\"2.90\",\"OR\":\"0\"}");
        config.put(
                TaxSettings.FEE_RULES,
                "[{\"code\":\"CO_RETAIL_DELIVERY_FEE\",\"state\":\"CO\",\"amount\":\"0.29\",\"scope\":\"ORDER\","
                        + "\"minTaxableAmount\":\"0.01\",\"effectiveFrom\":\"2025-07-01\"}]");
        service = service(Optional.of(stripe));
    }

    TaxProviderService service(Optional<TaxEngine> client) {
        return new TaxProviderService(
                client,
                new TaxSettings(sysConfig, json),
                (k, c) -> stripeFlag.get(),
                txns,
                reversals,
                ids::getAndIncrement,
                json,
                Clock.fixed(Instant.parse("2026-11-20T18:00:00Z"), ZoneOffset.UTC));
    }

    GroupTax stripeResult(String group, String calcId) {
        return new GroupTax(
                group,
                calcId,
                Map.of("C", Money.usd("6.15")),
                Money.zero(),
                Map.of(),
                false,
                Instant.parse("2027-02-18T00:00:00Z"));
    }

    /**
     * 迁移前测试用 {@code new StripeApiException(status, type, code, message, cause)} 造引擎失败；平台不再有 Stripe 客户端（平台 SPI 计划 M4），
     * 这里按旧的状态位语义（unavailable / outage / addressInvalid）造同样含义的 {@link TaxEngineException}，用例与断言不变。
     */
    static TaxEngineException stripeError(int status, String type, String code, String message, Throwable cause) {
        boolean unavailable = status == 0 || status == 401 || status == 403 || status == 429 || status >= 500;
        boolean inconsistent = "inconsistent_response".equals(type);
        boolean addressInvalid =
                code != null && (code.endsWith("location_invalid") || code.endsWith("address_invalid"));
        TaxEngineException.Kind kind = addressInvalid
                ? TaxEngineException.Kind.ADDRESS_INVALID
                : unavailable ? TaxEngineException.Kind.UNAVAILABLE : TaxEngineException.Kind.REJECTED;
        return new TaxEngineException(
                kind,
                unavailable && !inconsistent,
                type,
                "stripe " + status + " " + type + "/" + code + ": " + message,
                cause);
    }

    @Test
    void stripeForAllGroupsAddsRuleFees() {
        when(stripe.calculate(any(), eq(caGroup()))).thenReturn(stripeResult("1-CA", "taxcalc_ca"));
        when(stripe.calculate(any(), eq(njGroup()))).thenReturn(stripeResult("1-NJ", "taxcalc_nj"));
        TaxQuote q = service.quote(request(DENVER, caGroup(), njGroup()));
        assertThat(q.provider()).isEqualTo("STRIPE_TAX");
        assertThat(q.estimated()).isFalse();
        assertThat(q.groups()).extracting(GroupTax::calculationId).containsExactly("taxcalc_ca", "taxcalc_nj");
        assertThat(q.groups().get(0).regulatoryFees()).containsEntry("CO_RETAIL_DELIVERY_FEE", Money.usd("0.29"));
        assertThat(q.groups().get(1).regulatoryFees()).isEmpty();
    }

    @Test
    void unavailableOrRejectedGroupFallsBackAndIsMarked() {
        config.put(TaxSettings.STRIPE_COOLDOWN, "0"); // 只看单次计价的分组降级（冷却见下一组用例）
        when(stripe.calculate(any(), eq(caGroup()))).thenThrow(stripeError(0, "network", null, "timeout", null));
        when(stripe.calculate(any(), eq(njGroup()))).thenReturn(stripeResult("1-NJ", "taxcalc_nj"));
        TaxQuote mixed = service.quote(request(DENVER, caGroup(), njGroup()));
        assertThat(mixed.provider()).isEqualTo("MIXED");
        assertThat(mixed.estimated()).isTrue();
        assertThat(mixed.groups().get(0).estimated()).isTrue();
        assertThat(mixed.groups().get(0).calculationId()).isNull();
        assertThat(mixed.groups().get(0).taxByLine()).containsEntry("A", Money.usd("2.15"));

        when(stripe.calculate(any(), any()))
                .thenThrow(stripeError(400, "invalid_request_error", "parameter_invalid", "x", null));
        TaxQuote fallback = service.quote(request(DENVER, caGroup()));
        assertThat(fallback.provider()).isEqualTo("FALLBACK");
    }

    @Test
    void fallbackIsCountedWithStripeState() {
        io.micrometer.core.instrument.simple.SimpleMeterRegistry registry =
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        service.setMeterRegistry(registry);
        when(stripe.calculate(any(), any())).thenThrow(stripeError(0, "network", null, "timeout", null));
        service.quote(request(DENVER, caGroup()));
        stripeFlag.set(false);
        service.quote(request(DENVER, caGroup()));
        assertThat(registry.get("shop_tax_fallback")
                        .tag("stripe_enabled", "true")
                        .counter()
                        .count())
                .isEqualTo(1);
        assertThat(registry.get("shop_tax_fallback")
                        .tag("stripe_enabled", "false")
                        .counter()
                        .count())
                .isEqualTo(1);
    }

    /** 可前进的时钟（冷却到期）。 */
    static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-11-20T18:00:00Z");

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    TaxProviderService service(MutableClock clock) {
        return new TaxProviderService(
                Optional.of(stripe),
                new TaxSettings(sysConfig, json),
                (k, c) -> stripeFlag.get(),
                txns,
                reversals,
                ids::getAndIncrement,
                json,
                clock);
    }

    /** UAT E32：Stripe Tax 不可用后冷却期内不再调用（同一次计价的后续分组也直接降级），到期后恢复调用。 */
    @Test
    void outageStartsCooldownThenStripeIsCalledAgain() {
        MutableClock clock = new MutableClock();
        TaxProviderService svc = service(clock);
        when(stripe.calculate(any(), any())).thenThrow(stripeError(0, "network", null, "timeout", null));
        TaxQuote first = svc.quote(request(DENVER, caGroup(), njGroup()));
        assertThat(first.provider()).isEqualTo("FALLBACK");
        verify(stripe, org.mockito.Mockito.times(1)).calculate(any(), any()); // 第二个分组没有再等超时

        clock.now = clock.now.plusSeconds(59);
        assertThat(svc.quote(request(DENVER, caGroup())).provider()).isEqualTo("FALLBACK");
        verify(stripe, org.mockito.Mockito.times(1)).calculate(any(), any());

        org.mockito.Mockito.reset(stripe);
        when(stripe.calculate(any(), eq(caGroup()))).thenReturn(stripeResult("1-CA", "taxcalc_ca"));
        clock.now = clock.now.plusSeconds(1);
        assertThat(svc.quote(request(DENVER, caGroup())).provider()).isEqualTo("STRIPE_TAX");
    }

    @Test
    void cooldownIsConfigurableAndFallbackDisabledStillRejects() {
        MutableClock clock = new MutableClock();
        TaxProviderService svc = service(clock);
        config.put(TaxSettings.STRIPE_COOLDOWN, "PT10S");
        when(stripe.calculate(any(), any())).thenThrow(stripeError(503, "api_error", null, "down", null));
        svc.quote(request(DENVER, caGroup()));
        // 冷却中 + 降级关闭：照常拒绝结算（gap_flows TAX 第二段）
        config.put(TaxSettings.FALLBACK_ENABLED, "false");
        assertThatThrownBy(() -> svc.quote(request(DENVER, caGroup())))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(TaxError.CHANNEL_TAX_UNAVAILABLE.code()));
        verify(stripe, org.mockito.Mockito.times(1)).calculate(any(), any());
        config.put(TaxSettings.FALLBACK_ENABLED, "true");
        clock.now = clock.now.plusSeconds(10);
        svc.quote(request(DENVER, caGroup()));
        verify(stripe, org.mockito.Mockito.times(2)).calculate(any(), any());
        // 非法配置按默认 60 秒；负数按不冷却
        config.put(TaxSettings.STRIPE_COOLDOWN, "soon");
        assertThat(new TaxSettings(sysConfig, json).stripeCooldown()).isEqualTo(java.time.Duration.ofSeconds(60));
        config.put(TaxSettings.STRIPE_COOLDOWN, "-PT5S");
        assertThat(new TaxSettings(sysConfig, json).stripeCooldown()).isEqualTo(java.time.Duration.ZERO);
    }

    /** 请求被拒（参数）、地址无效、引擎响应不一致不是渠道故障，不触发冷却；提交不受冷却影响。 */
    @Test
    void onlyOutagesStartCooldownAndCommitIgnoresIt() {
        MutableClock clock = new MutableClock();
        TaxProviderService svc = service(clock);
        when(stripe.calculate(any(), any()))
                .thenThrow(stripeError(400, "invalid_request_error", "parameter_invalid", "x", null))
                .thenThrow(stripeError(400, "invalid_request_error", "customer_tax_location_invalid", "bad", null))
                .thenThrow(stripeError(0, "inconsistent_response", null, "mismatch", null))
                .thenReturn(stripeResult("1-CA", "taxcalc_ca"));
        svc.quote(request(DENVER, caGroup()));
        assertThatThrownBy(() -> svc.quote(request(DENVER, caGroup()))).isInstanceOf(BizException.class);
        svc.quote(request(DENVER, caGroup()));
        assertThat(svc.quote(request(DENVER, caGroup())).provider()).isEqualTo("STRIPE_TAX");

        org.mockito.Mockito.reset(stripe);
        when(stripe.calculate(any(), any())).thenThrow(stripeError(0, "network", null, "timeout", null));
        svc.quote(request(DENVER, caGroup()));
        when(txns.selectOne(any())).thenReturn(txnRow("PENDING"));
        when(stripe.createTransaction("taxcalc_1", "S100"))
                .thenReturn(new TaxEngine.Transaction("tax_1", List.of(), Money.usd("0"), Money.usd("0")));
        svc.commit("taxcalc_1", "S100");
        verify(stripe).createTransaction("taxcalc_1", "S100");
    }

    @Test
    void flagOffOrNoKeyUsesFallbackOnly() {
        stripeFlag.set(false);
        assertThat(service.quote(request(DENVER, caGroup())).provider()).isEqualTo("FALLBACK");
        stripeFlag.set(true);
        assertThat(service(Optional.empty()).quote(request(DENVER, caGroup())).provider())
                .isEqualTo("FALLBACK");
        verify(stripe, never()).calculate(any(), any());
    }

    @Test
    void fallbackDisabledOrUnknownStateIsUnavailable() {
        stripeFlag.set(false);
        config.put(TaxSettings.FALLBACK_ENABLED, "false");
        assertThatThrownBy(() -> service.quote(request(DENVER, caGroup())))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(TaxError.CHANNEL_TAX_UNAVAILABLE.code()));
        config.put(TaxSettings.FALLBACK_ENABLED, "true");
        TaxAddress guam = new TaxAddress("1", null, "Hagatna", "GU", "96910", "US");
        assertThatThrownBy(() -> service.quote(request(guam, caGroup())))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(TaxError.CHANNEL_TAX_UNAVAILABLE.code()));
    }

    @Test
    void invalidAddress() {
        assertThatThrownBy(() -> service.quote(request(null, caGroup())))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(TaxError.CHANNEL_TAX_ADDRESS_INVALID.code()));
        assertThatThrownBy(() -> service.quote(request(new TaxAddress("1", null, "X", " ", "1", "US"), caGroup())))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.quote(request(new TaxAddress("1", null, "X", null, "1", "US"), caGroup())))
                .isInstanceOf(BizException.class);
        when(stripe.calculate(any(), any()))
                .thenThrow(stripeError(400, "invalid_request_error", "customer_tax_location_invalid", "bad", null));
        assertThatThrownBy(() -> service.quote(request(DENVER, caGroup())))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(TaxError.CHANNEL_TAX_ADDRESS_INVALID.code()));
    }

    static TaxTransactionRow txnRow(String status) {
        TaxTransactionRow r = new TaxTransactionRow();
        r.id = 7L;
        r.version = 0;
        r.status = status;
        r.calculationId = "taxcalc_1";
        r.orderNo = "S100";
        r.providerTxnId = "tax_1";
        r.lineItems = "[{\"reference\":\"A\",\"lineItemId\":\"tax_li_A\",\"amount\":\"74.28\",\"amountTax\":\"7.06\"},"
                + "{\"reference\":\"B\",\"lineItemId\":\"tax_li_B\",\"amount\":\"27.86\",\"amountTax\":\"2.65\"}]";
        r.shippingAmount = new BigDecimal("6.50");
        r.shippingTax = new BigDecimal("0.14");
        return r;
    }

    @Test
    void commitIsIdempotentAndClassifiesErrors() {
        when(txns.selectOne(any())).thenReturn(txnRow("PENDING"));
        when(stripe.createTransaction("taxcalc_1", "S100"))
                .thenReturn(new TaxEngine.Transaction(
                        "tax_1",
                        List.of(new TaxEngine.TransactionLine("A", "tax_li_A", Money.usd("74.28"), Money.usd("7.06"))),
                        Money.usd("6.50"),
                        Money.usd("0.14")));
        service.commit("taxcalc_1", "S100");
        verify(txns)
                .markCommitted(
                        eq(7L),
                        eq(0),
                        eq("tax_1"),
                        anyString(),
                        eq(new BigDecimal("6.50")),
                        eq(new BigDecimal("0.14")),
                        any());

        // 已提交：不再调用 Stripe（含订单号不一致的告警分支）
        when(txns.selectOne(any())).thenReturn(txnRow("COMMITTED"));
        service.commit("taxcalc_1", "S100");
        service.commit("taxcalc_1", "S999");
        verify(stripe, org.mockito.Mockito.times(1)).createTransaction(anyString(), anyString());

        when(txns.selectOne(any())).thenReturn(txnRow("PENDING"));
        when(stripe.createTransaction("taxcalc_x", "S100"))
                .thenThrow(stripeError(503, "api_error", null, "down", null));
        assertThatThrownBy(() -> service.commit("taxcalc_x", "S100"))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(TaxError.CHANNEL_TAX_UNAVAILABLE.code()));
        when(stripe.createTransaction("taxcalc_old", "S100"))
                .thenThrow(stripeError(404, "invalid_request_error", "resource_missing", "gone", null));
        assertThatThrownBy(() -> service.commit("taxcalc_old", "S100"))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(TaxError.CHANNEL_TAX_CALCULATION_EXPIRED.code()));
        assertThatThrownBy(() -> service.commit(" ", "S100")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service(Optional.empty()).commit("taxcalc_1", "S100"))
                .isInstanceOf(BizException.class);
    }

    static TaxReversalRow reversalRow(String status) {
        TaxReversalRow r = new TaxReversalRow();
        r.id = 9L;
        r.version = 0;
        r.status = status;
        return r;
    }

    @Test
    @SuppressWarnings("unchecked")
    void priorReversalsAreCountedOnlyForTheTransactionBeingReversed() {
        // 改地址整笔冲回的是原交易；对重新提交的新交易（id 7）整单退款只看新交易上的冲回
        when(txns.selectOne(any())).thenReturn(txnRow("COMMITTED"));
        when(reversals.selectOne(any())).thenReturn(null, reversalRow("PENDING"));
        when(reversals.selectCount(any())).thenReturn(0L);
        when(stripe.createReversal(anyString(), anyString(), anyBoolean(), anyList(), any(), any()))
                .thenReturn("tax_rev");
        service.reverse(
                "S100",
                "R1",
                List.of(
                        new TaxReverseLine("A", Money.usd("74.28"), Money.usd("7.06")),
                        new TaxReverseLine("B", Money.usd("27.86"), Money.usd("2.65")),
                        new TaxReverseLine("SHIPPING:S100", Money.usd("6.50"), Money.usd("0.14"))));
        org.mockito.ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.Wrapper<TaxReversalRow>> query =
                org.mockito.ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.Wrapper.class);
        verify(reversals).selectCount(query.capture());
        com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<TaxReversalRow> w =
                (com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<TaxReversalRow>) query.getValue();
        assertThat(w.getSqlSegment()).contains("tax_transaction_id").doesNotContain("order_no");
        assertThat(w.getParamNameValuePairs()).containsValue(7L);
        verify(stripe).createReversal(eq("tax_1"), eq("R1"), eq(true), anyList(), any(), any());
        // 完成时记下实际冲回的交易
        verify(reversals).markCompleted(eq(9L), eq(0), eq(7L), eq("tax_rev"), any());
    }

    @Test
    void reverseChoosesFullOrPartialMode() {
        when(txns.selectOne(any())).thenReturn(txnRow("COMMITTED"));
        when(reversals.selectOne(any())).thenReturn(null, reversalRow("PENDING"));
        when(reversals.selectCount(any())).thenReturn(0L);
        when(stripe.createReversal(anyString(), anyString(), anyBoolean(), anyList(), any(), any()))
                .thenReturn("tax_rev");

        // 整单冲回（含运费行）→ full
        service.reverse(
                "S100",
                "R1",
                List.of(
                        new TaxReverseLine("A", Money.usd("74.28"), Money.usd("7.06")),
                        new TaxReverseLine("B", Money.usd("27.86"), Money.usd("2.65")),
                        new TaxReverseLine("SHIPPING:S100", Money.usd("6.50"), Money.usd("0.14"))));
        verify(stripe).createReversal(eq("tax_1"), eq("R1"), eq(true), anyList(), any(), any());
        verify(reversals).markCompleted(9L, 0, 7L, "tax_rev", java.time.LocalDateTime.of(2026, 11, 20, 18, 0));

        // 部分冲回：同一行拆成两条也合并
        when(reversals.selectOne(any())).thenReturn(null, reversalRow("PENDING"));
        service.reverse(
                "S100",
                "R2",
                List.of(
                        new TaxReverseLine("B", Money.usd("10.00"), Money.usd("0.95")),
                        new TaxReverseLine("B", Money.usd("3.93"), Money.usd("0.37"))));
        verify(stripe)
                .createReversal(
                        eq("tax_1"),
                        eq("R2"),
                        eq(false),
                        eq(List.of(new TaxEngine.ReversalLine("tax_li_B", "B", Money.usd("13.93"), Money.usd("1.32")))),
                        eq(Money.zero()),
                        eq(Money.zero()));

        // 已有冲回后即使金额等于全额也按 partial
        when(reversals.selectOne(any())).thenReturn(null, reversalRow("PENDING"));
        when(reversals.selectCount(any())).thenReturn(1L);
        service.reverse(
                "S100",
                "R3",
                List.of(
                        new TaxReverseLine("A", Money.usd("74.28"), Money.usd("7.06")),
                        new TaxReverseLine("B", Money.usd("27.86"), Money.usd("2.65")),
                        new TaxReverseLine("SHIPPING:S100", Money.usd("6.50"), Money.usd("0.14"))));
        verify(stripe).createReversal(eq("tax_1"), eq("R3"), eq(false), anyList(), any(), any());
    }

    @Test
    void reverseIdempotencyAndErrors() {
        when(reversals.selectOne(any())).thenReturn(reversalRow("COMPLETED"));
        service.reverse("S100", "R1", List.of());
        verify(txns, never()).selectOne(any());

        when(reversals.selectOne(any())).thenReturn(null);
        when(txns.selectOne(any())).thenReturn(null);
        assertThatThrownBy(() -> service.reverse("S100", "R2", List.of()))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(TaxError.CHANNEL_TAX_UNAVAILABLE.code()));

        TaxTransactionRow noLines = txnRow("COMMITTED");
        noLines.lineItems = null;
        noLines.shippingAmount = null;
        noLines.shippingTax = null;
        when(txns.selectOne(any())).thenReturn(noLines);
        assertThatThrownBy(() ->
                        service.reverse("S100", "R2", List.of(new TaxReverseLine("Z", Money.usd("1"), Money.zero()))))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(TaxError.CHANNEL_TAX_REVERSE_INVALID.code()));
        when(txns.selectOne(any())).thenReturn(txnRow("COMMITTED"));
        assertThatThrownBy(() ->
                        service.reverse("S100", "R2", List.of(new TaxReverseLine("A", Money.usd("-1"), Money.zero()))))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.reverse(
                        "S100", "R2", List.of(new TaxReverseLine("A", Money.usd("1"), Money.usd("-1")))))
                .isInstanceOf(BizException.class);

        when(reversals.selectOne(any())).thenReturn(null, reversalRow("PENDING"), null, reversalRow("PENDING"));
        when(stripe.createReversal(anyString(), eq("R4"), anyBoolean(), anyList(), any(), any()))
                .thenThrow(stripeError(0, "network", null, "timeout", null));
        assertThatThrownBy(() -> service.reverse(
                        "S100", "R4", List.of(new TaxReverseLine("A", Money.usd("1"), Money.usd("0.10")))))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(TaxError.CHANNEL_TAX_UNAVAILABLE.code()));
        when(stripe.createReversal(anyString(), eq("R5"), anyBoolean(), anyList(), any(), any()))
                .thenThrow(stripeError(400, "invalid_request_error", "amount_too_large", "x", null));
        assertThatThrownBy(() -> service.reverse(
                        "S100", "R5", List.of(new TaxReverseLine("A", Money.usd("1"), Money.usd("0.10")))))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(TaxError.CHANNEL_TAX_REVERSE_INVALID.code()));
        verify(reversals, never()).markCompleted(anyLong(), anyInt(), anyLong(), anyString(), any());

        when(reversals.selectOne(any())).thenReturn(null);
        assertThatThrownBy(() -> service(Optional.empty()).reverse("S100", "R6", List.of()))
                .isInstanceOf(BizException.class);
    }

    @Test
    void settingsParseAndKeepLastGoodValue() {
        TaxSettings settings = new TaxSettings(sysConfig, json);
        config.put(TaxSettings.FREIGHT_TAXABLE, " ny, wa ,");
        assertThat(settings.fallbackRates().freightTaxableStates()).containsExactlyInAnyOrder("NY", "WA");
        assertThat(settings.fallbackRates().nontaxableTaxCodes()).containsExactly("txcd_00000000");
        assertThat(settings.fallbackRates().rate("co")).contains(new BigDecimal("0.0290"));
        assertThat(settings.feeRules()).hasSize(1);
        assertThat(settings.fallbackEnabled()).isTrue();

        config.put(TaxSettings.RATES, "{\"CO\":\"99\"}");
        assertThat(settings.fallbackRates().rate("CO")).contains(new BigDecimal("0.0290"));
        config.put(TaxSettings.RATES, "not json");
        assertThat(settings.fallbackRates().statePercent()).containsKey("CO");
        config.put(TaxSettings.RATES, "{\"CO\":\"3.00\"}");
        assertThat(settings.fallbackRates().rate("CO")).contains(new BigDecimal("0.0300"));

        config.put(TaxSettings.FEE_RULES, "[{\"code\":\"\",\"state\":\"CO\",\"amount\":\"1\"}]");
        assertThat(settings.feeRules()).hasSize(1);
        config.put(
                TaxSettings.FEE_RULES,
                "[{\"code\":\"X\",\"state\":\"wa\",\"amount\":\"1.00\",\"scope\":\"SHIPMENT\",\"effectiveTo\":\"2030-01-01\"}]");
        assertThat(settings.feeRules().getFirst().state()).isEqualTo("WA");
        assertThat(settings.feeRules().getFirst().minTaxableAmount()).isEqualTo(Money.zero());

        config.remove(TaxSettings.RATES);
        assertThat(new TaxSettings(sysConfig, json).fallbackRates().statePercent())
                .isEmpty();
    }

    /** 已登记州（变更 iteration-5 #253）：维护后未登记或未生效的州备用税率按 0；未维护不改变行为。 */
    @org.junit.jupiter.api.Test
    void registeredStatesLimitFallbackRatesOnceMaintained() {
        config.put(TaxSettings.RATES, "{\"NJ\":\"6.625\",\"CA\":\"7.25\",\"NY\":\"4\"}");
        TaxSettings settings = new TaxSettings(sysConfig, json);
        java.time.LocalDate today = java.time.LocalDate.of(2027, 1, 10);
        assertThat(settings.fallbackRates(today).rate("CA")).contains(new java.math.BigDecimal("0.0725"));

        config.put(
                TaxSettings.REGISTERED_STATES,
                "[{\"state\":\"NJ\",\"effectiveDate\":\"2027-01-10\"},{\"state\":\"NY\",\"effectiveDate\":\"2027-01-11\"}]");
        assertThat(settings.fallbackRates(today).rate("NJ")).contains(new java.math.BigDecimal("0.06625"));
        assertThat(settings.fallbackRates(today).rate("NY").orElseThrow().signum())
                .isZero();
        assertThat(settings.fallbackRates(today).rate("CA").orElseThrow().signum())
                .isZero();
        assertThat(settings.fallbackRates(today.plusDays(1)).rate("NY")).contains(new java.math.BigDecimal("0.04"));
        // 不在税率表中的州仍是“无法估算”
        assertThat(settings.fallbackRates(today).rate("TX")).isEmpty();
    }

    // ---------------------------------------------------------------- 改地址 adjust（迭代 3 变更 #104）

    com.yuanyuan.channel.tax.api.TaxProvider.TaxRequest adjustRequest() {
        com.yuanyuan.channel.tax.api.TaxProvider.TaxGroup g = new com.yuanyuan.channel.tax.api.TaxProvider.TaxGroup(
                "S100", null, njGroup().lines(), Money.usd("4.49"));
        return new com.yuanyuan.channel.tax.api.TaxProvider.TaxRequest("SUBMIT", "USD", DENVER, List.of(g));
    }

    @Test
    void adjustWithoutCommittedTransactionOnlyRequotes() {
        when(stripe.calculate(any(), any())).thenReturn(stripeResult("S100", "taxcalc_new"));
        when(reversals.selectOne(any())).thenReturn(null);
        when(txns.selectOne(any())).thenReturn(null);
        TaxQuote q = service.adjust("S100", "AC1", adjustRequest());
        assertThat(q.groups().getFirst().calculationId()).isEqualTo("taxcalc_new");
        verify(stripe, never()).createReversal(anyString(), anyString(), anyBoolean(), anyList(), any(), any());
    }

    @Test
    void adjustReversesOriginalAndCommitsNewCalculation() {
        when(stripe.calculate(any(), any())).thenReturn(stripeResult("S100", "taxcalc_new"));
        TaxTransactionRow pending = txnRow("PENDING");
        pending.calculationId = "taxcalc_new";
        when(reversals.selectOne(any())).thenReturn(null, reversalRow("PENDING"));
        when(txns.selectOne(any())).thenReturn(txnRow("COMMITTED"), pending);
        when(stripe.createReversal(eq("tax_1"), eq("AC-AC1"), eq(true), anyList(), any(), any()))
                .thenReturn("taxrv_1");
        when(stripe.createTransaction("taxcalc_new", "S100-AC1"))
                .thenReturn(new TaxEngine.Transaction("tax_2", List.of(), Money.usd("4.49"), Money.zero()));
        service.adjust("S100", "AC1", adjustRequest());
        // 整笔冲回记录的应税额 = 行合计 + 运费，税额 = 行税合计 + 运费税
        verify(reversals)
                .insertPending(
                        anyLong(),
                        eq("AC-AC1"),
                        eq("S100"),
                        eq(7L),
                        eq("FULL"),
                        eq(new BigDecimal("108.64")),
                        eq(new BigDecimal("9.85")),
                        eq("USD"),
                        any());
        verify(reversals).markCompleted(eq(9L), eq(0), eq(7L), eq("taxrv_1"), any());
        verify(txns).markReversed(eq(7L), any());
        // Stripe 的 reference 全局唯一：子单号已被原交易占用，重新提交用“子单号-改地址单号”
        verify(stripe).createTransaction("taxcalc_new", "S100-AC1");
    }

    @Test
    void adjustRecordsTheReversalBeforeRecommitSoAFailedCommitOnlyRetriesTheCommit() {
        // 基线 F07：重新提交失败时冲回记录与原交易 REVERSED 已单独提交（这里没有事务管理器，按调用顺序断言），重放只补提交
        when(stripe.calculate(any(), any())).thenReturn(stripeResult("S100", "taxcalc_new"));
        TaxTransactionRow pending = txnRow("PENDING");
        pending.calculationId = "taxcalc_new";
        when(reversals.selectOne(any())).thenReturn(null, reversalRow("PENDING"));
        when(txns.selectOne(any())).thenReturn(txnRow("COMMITTED"), pending);
        when(stripe.createReversal(eq("tax_1"), eq("AC-AC1"), eq(true), anyList(), any(), any()))
                .thenReturn("taxrv_1");
        when(stripe.createTransaction("taxcalc_new", "S100-AC1"))
                .thenThrow(stripeError(400, "invalid_request_error", null, "reference already used", null));
        assertThatThrownBy(() -> service.adjust("S100", "AC1", adjustRequest())).isInstanceOf(BizException.class);
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(reversals, txns, stripe);
        order.verify(reversals).markCompleted(eq(9L), eq(0), eq(7L), eq("taxrv_1"), any());
        order.verify(txns).markReversed(eq(7L), any());
        order.verify(stripe).createTransaction("taxcalc_new", "S100-AC1");
        assertThat(TaxProviderService.recommitReference("S100", "AC1")).isEqualTo("S100-AC1");
    }

    @Test
    void adjustReplayFinishesPendingStepsWithoutReversingAgain() {
        when(stripe.calculate(any(), any())).thenReturn(stripeResult("S100", "taxcalc_new2"));
        TaxReversalRow done = reversalRow("COMPLETED");
        done.taxTransactionId = 7L;
        when(reversals.selectOne(any())).thenReturn(done);
        // 冲回后提交新计算之前中断：原交易仍是 COMMITTED → 标记冲回，再提交
        TaxTransactionRow pending = txnRow("PENDING");
        pending.calculationId = "taxcalc_new2";
        when(txns.selectOne(any())).thenReturn(txnRow("COMMITTED"), null, pending);
        when(txns.selectById(7L)).thenReturn(txnRow("COMMITTED"));
        when(stripe.createTransaction("taxcalc_new2", "S100-AC1"))
                .thenReturn(new TaxEngine.Transaction("tax_3", List.of(), Money.zero(), Money.zero()));
        service.adjust("S100", "AC1", adjustRequest());
        verify(txns).markReversed(eq(7L), any());
        verify(stripe).createTransaction("taxcalc_new2", "S100-AC1");
        verify(stripe, never()).createReversal(anyString(), anyString(), anyBoolean(), anyList(), any(), any());
    }

    @Test
    void adjustNeedsEngineAndSkipsSameCalculation() {
        stripeFlag.set(false); // 降级估算
        when(reversals.selectOne(any())).thenReturn(null);
        when(txns.selectOne(any())).thenReturn(txnRow("COMMITTED"));
        assertThatThrownBy(() -> service.adjust("S100", "AC1", adjustRequest()))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(TaxError.CHANNEL_TAX_UNAVAILABLE.code()));
        stripeFlag.set(true);
        when(stripe.calculate(any(), any())).thenReturn(stripeResult("S100", "taxcalc_1"));
        service.adjust("S100", "AC1", adjustRequest());
        verify(stripe, never()).createReversal(anyString(), anyString(), anyBoolean(), anyList(), any(), any());
        when(stripe.calculate(any(), any())).thenReturn(stripeResult("S100", "taxcalc_9"));
        when(stripe.createReversal(anyString(), anyString(), anyBoolean(), anyList(), any(), any()))
                .thenThrow(stripeError(503, "api_error", null, "down", null));
        when(reversals.selectOne(any())).thenReturn(null, reversalRow("PENDING"));
        assertThatThrownBy(() -> service.adjust("S100", "AC2", adjustRequest())).isInstanceOf(BizException.class);
    }

    // ---------------------------------------------------------------- 价内含税（中国站 cn-#37）

    static final java.util.Currency CNY = java.util.Currency.getInstance("CNY");

    TaxProviderService inclusiveService() {
        TaxProviderService svc = service(Optional.of(stripe));
        svc.setInclusive(true);
        return svc;
    }

    static com.yuanyuan.channel.tax.api.TaxProvider.TaxRequest cnRequest(String taxCode, String freight) {
        TaxAddress hangzhou = new TaxAddress(null, null, "杭州市", "浙江省", "310000", "CN");
        com.yuanyuan.channel.tax.api.TaxProvider.TaxGroup g = new com.yuanyuan.channel.tax.api.TaxProvider.TaxGroup(
                "G1",
                null,
                List.of(
                        new com.yuanyuan.channel.tax.api.TaxProvider.TaxLine(
                                "L1",
                                com.yuanyuan.common.Quantity.of(2),
                                Money.of("226.00", CNY),
                                Money.of("0", CNY),
                                "1090511010000000000"),
                        new com.yuanyuan.channel.tax.api.TaxProvider.TaxLine(
                                "L2",
                                com.yuanyuan.common.Quantity.ONE,
                                Money.of("99.90", CNY),
                                Money.of("10.00", CNY),
                                taxCode)),
                Money.of(freight, CNY));
        return new com.yuanyuan.channel.tax.api.TaxProvider.TaxRequest("SUBMIT", "CNY", hangzhou, List.of(g));
    }

    @Test
    void inclusiveSiteSplitsTaxOutOfThePriceWithoutStripeFallbackOrFees() {
        config.put(
                com.yuanyuan.common.config.InclusiveTaxRates.KEY,
                "1090511010000000000=0.13,3040201000000000000=0.06,SHIPPING=0.09");
        TaxQuote q = inclusiveService().quote(cnRequest("3040201000000000000", "10.00"));

        assertThat(q.provider()).isEqualTo("CN_INCLUSIVE");
        assertThat(q.estimated()).isFalse();
        GroupTax g = q.groups().getFirst();
        assertThat(g.calculationId()).isNull();
        assertThat(g.estimated()).isFalse();
        // 应付税为 0：价格已含税
        assertThat(g.taxByLine()).containsOnlyKeys("L1", "L2");
        assertThat(g.taxByLine().values()).allMatch(Money::isZero);
        assertThat(g.freightTax().isZero()).isTrue();
        assertThat(g.regulatoryFees()).isEmpty();
        // 226.00 × 0.13 / 1.13 = 26.00；(99.90 − 10.00) × 0.06 / 1.06 = 5.0886… → 5.09；运费 10.00 × 0.09 / 1.09 = 0.83
        assertThat(g.inclusive().taxByLine())
                .containsEntry("L1", Money.of("26.00", CNY))
                .containsEntry("L2", Money.of("5.09", CNY));
        assertThat(g.inclusive().rateByLine())
                .containsEntry("L1", new BigDecimal("0.13"))
                .containsEntry("L2", new BigDecimal("0.06"));
        assertThat(g.inclusive().freightTax()).isEqualTo(Money.of("0.83", CNY));
        assertThat(g.inclusive().freightRate()).isEqualByComparingTo("0.09");
        verify(stripe, never()).calculate(any(), any());
    }

    @Test
    void inclusiveSiteRefusesLinesOrFreightWithoutARate() {
        config.put(com.yuanyuan.common.config.InclusiveTaxRates.KEY, "1090511010000000000=0.13");
        TaxProviderService svc = inclusiveService();
        // 税码没配税率
        assertThatThrownBy(() -> svc.quote(cnRequest("3040201000000000000", "0")))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("CHANNEL_TAX_RATE_MISSING"));
        // 税码为空
        assertThatThrownBy(() -> svc.quote(cnRequest(null, "0")))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("CHANNEL_TAX_RATE_MISSING"));
        // 有运费而没配运费税率；免运费时不需要
        config.put(
                com.yuanyuan.common.config.InclusiveTaxRates.KEY, "1090511010000000000=0.13,3040201000000000000=0.06");
        assertThatThrownBy(() -> svc.quote(cnRequest("3040201000000000000", "8.00")))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("CHANNEL_TAX_RATE_MISSING"));
        GroupTax free =
                svc.quote(cnRequest("3040201000000000000", "0")).groups().getFirst();
        assertThat(free.inclusive().freightTax().isZero()).isTrue();
        assertThat(free.inclusive().freightRate()).isNull();
    }

    @Test
    void inclusiveSiteNeverReversesAndAdjustOnlyRequotes() {
        config.put(
                com.yuanyuan.common.config.InclusiveTaxRates.KEY,
                "1090511010000000000=0.13,3040201000000000000=0.06,SHIPPING=0.09");
        TaxProviderService svc = inclusiveService();
        svc.reverse("O1", "R1", List.of(new TaxReverseLine("L1", Money.of("10.00", CNY), Money.of("1.00", CNY))));
        TaxQuote q = svc.adjust("O1", "C1", cnRequest("3040201000000000000", "10.00"));
        assertThat(q.provider()).isEqualTo("CN_INCLUSIVE");
        verify(txns, never()).insertPending(anyLong(), anyString(), anyString(), anyString(), anyString(), any());
        verify(reversals, never())
                .insertPending(
                        anyLong(), anyString(), anyString(), anyLong(), anyString(), any(), any(), anyString(), any());
        verify(stripe, never()).createReversal(anyString(), anyString(), anyBoolean(), anyList(), any(), any());
    }
}
