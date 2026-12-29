package com.yuanyuan.promotion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.events.promotion.BudgetAlert;
import com.yuanyuan.events.promotion.CouponExpiring;
import com.yuanyuan.promotion.api.Bearer;
import com.yuanyuan.promotion.api.CouponPurpose;
import com.yuanyuan.promotion.api.CouponType;
import com.yuanyuan.promotion.api.CouponValidity;
import com.yuanyuan.promotion.api.Distribution;
import com.yuanyuan.promotion.api.FreeShippingRule;
import com.yuanyuan.promotion.api.PromotionAdminApi.CouponTemplateUpsertCommand;
import com.yuanyuan.promotion.api.PromotionAdminApi.PromotionUpsertCommand;
import com.yuanyuan.promotion.api.PromotionError;
import com.yuanyuan.promotion.api.PromotionStatus;
import com.yuanyuan.promotion.api.PromotionType;
import com.yuanyuan.promotion.api.ThresholdRules;
import com.yuanyuan.promotion.api.Tier;
import com.yuanyuan.promotion.api.ValidityType;
import com.yuanyuan.promotion.domain.BudgetRef;
import com.yuanyuan.promotion.infrastructure.CouponIssueBatchMapper;
import com.yuanyuan.promotion.infrastructure.CouponIssueBatchRow;
import com.yuanyuan.promotion.infrastructure.CouponMapper;
import com.yuanyuan.promotion.infrastructure.CouponRow;
import com.yuanyuan.promotion.infrastructure.CouponTemplateMapper;
import com.yuanyuan.promotion.infrastructure.CouponTemplateRow;
import com.yuanyuan.promotion.infrastructure.PromoCodeMapper;
import com.yuanyuan.promotion.infrastructure.PromoCodeRow;
import com.yuanyuan.promotion.infrastructure.PromotionMapper;
import com.yuanyuan.promotion.infrastructure.PromotionRow;
import com.yuanyuan.user.api.CustomerLifecycleApi;
import com.yuanyuan.user.api.CustomerStage;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;

class PromotionApplicationTest {

    static final Instant NOW = Instant.parse("2026-12-10T18:00:00Z");
    static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    // ---------------------------------------------------------------- 规则校验

    static PromotionUpsertCommand promo(
            PromotionType type, List<Tier> tiers, FreeShippingRule fs, Money budget, Bearer b) {
        return new PromotionUpsertCommand(
                null,
                null,
                1L,
                type,
                "Promo",
                null,
                tiers == null ? null : new ThresholdRules(tiers),
                fs,
                null,
                true,
                false,
                null,
                null,
                NOW,
                null,
                budget,
                b,
                1L);
    }

    static Tier tier(String t, String d) {
        return new Tier(Money.usd(t), Money.usd(d));
    }

    static void invalid(Runnable r, PromotionError code) {
        assertThatThrownBy(r::run)
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(code.code()));
    }

    @Test
    void promotionValidation() {
        Money b = Money.usd("100");
        PromotionRules.validatePromotion(
                promo(PromotionType.ORDER_THRESHOLD, List.of(tier("100", "15"), tier("50", "5")), null, b, null));
        PromotionRules.validatePromotion(promo(
                PromotionType.FREE_SHIPPING, null, new FreeShippingRule(Money.usd("35"), null), null, Bearer.SELLER));
        invalid(
                () -> PromotionRules.validatePromotion(promo(PromotionType.GIFT, null, null, b, null)),
                PromotionError.PROMO_RULE_INVALID);
        invalid(
                () -> PromotionRules.validatePromotion(promo(PromotionType.ORDER_THRESHOLD, List.of(), null, b, null)),
                PromotionError.PROMO_RULE_INVALID);
        invalid(
                () -> PromotionRules.validatePromotion(
                        promo(PromotionType.ORDER_THRESHOLD, List.of(tier("10", "10")), null, b, null)),
                PromotionError.PROMO_RULE_INVALID);
        invalid(
                () -> PromotionRules.validatePromotion(
                        promo(PromotionType.ORDER_THRESHOLD, List.of(tier("50", "5"), tier("50", "6")), null, b, null)),
                PromotionError.PROMO_RULE_INVALID);
        invalid(
                () -> PromotionRules.validatePromotion(promo(
                        PromotionType.ORDER_THRESHOLD, List.of(tier("50", "5"), tier("100", "5")), null, b, null)),
                PromotionError.PROMO_RULE_INVALID);
        invalid(
                () -> PromotionRules.validatePromotion(
                        promo(PromotionType.ORDER_THRESHOLD, List.of(tier("50", "0")), null, b, null)),
                PromotionError.PROMO_RULE_INVALID);
        invalid(
                () -> PromotionRules.validatePromotion(promo(PromotionType.FREE_SHIPPING, null, null, b, null)),
                PromotionError.PROMO_RULE_INVALID);
        invalid(
                () -> PromotionRules.validatePromotion(
                        promo(PromotionType.ORDER_THRESHOLD, List.of(tier("50", "5")), null, null, null)),
                PromotionError.PROMO_BUDGET_REQUIRED);
        invalid(
                () -> PromotionRules.validatePromotion(new PromotionUpsertCommand(
                        null,
                        null,
                        1L,
                        PromotionType.ORDER_THRESHOLD,
                        " ",
                        null,
                        null,
                        null,
                        null,
                        true,
                        false,
                        null,
                        null,
                        NOW,
                        null,
                        b,
                        null,
                        1L)),
                PromotionError.PROMO_RULE_INVALID);
        invalid(
                () -> PromotionRules.validatePromotion(new PromotionUpsertCommand(
                        null,
                        null,
                        1L,
                        PromotionType.ORDER_THRESHOLD,
                        "x",
                        null,
                        null,
                        null,
                        null,
                        true,
                        true,
                        null,
                        null,
                        NOW,
                        null,
                        b,
                        null,
                        1L)),
                PromotionError.PROMO_RULE_INVALID);
        invalid(
                () -> PromotionRules.validatePromotion(new PromotionUpsertCommand(
                        null,
                        null,
                        1L,
                        PromotionType.ORDER_THRESHOLD,
                        "x",
                        null,
                        null,
                        null,
                        null,
                        true,
                        false,
                        null,
                        null,
                        NOW,
                        NOW,
                        b,
                        null,
                        1L)),
                PromotionError.PROMO_RULE_INVALID);
        invalid(
                () -> PromotionRules.validatePromotion(new PromotionUpsertCommand(
                        null, null, null, null, "x", null, null, null, null, true, false, null, null, NOW, null, b,
                        null, 1L)),
                PromotionError.PROMO_RULE_INVALID);
    }

    static CouponTemplateUpsertCommand tpl(
            CouponType type,
            String face,
            String pct,
            String max,
            String threshold,
            CouponValidity v,
            Money budget,
            CouponPurpose purpose,
            Distribution d,
            Integer total) {
        return new CouponTemplateUpsertCommand(
                null,
                null,
                1L,
                "T",
                type,
                purpose,
                face == null ? null : Money.usd(face),
                pct == null ? null : new BigDecimal(pct),
                max == null ? null : Money.usd(max),
                threshold == null ? null : Money.usd(threshold),
                null,
                v,
                total,
                1,
                d,
                null,
                true,
                true,
                budget,
                null,
                null,
                1L);
    }

    /** 全站可用的券只能由平台出钱，运费券不支持（变更 iteration-5 #1067）。 */
    @Test
    void crossSellerTemplateMustBePlatformFundedGoodsCoupon() {
        PromotionRules.validateTemplate(crossSeller(CouponType.AMOUNT_OFF, Bearer.PLATFORM));
        PromotionRules.validateTemplate(crossSeller(CouponType.AMOUNT_OFF, null));
        invalid(
                () -> PromotionRules.validateTemplate(crossSeller(CouponType.AMOUNT_OFF, Bearer.SELLER)),
                PromotionError.PROMO_RULE_INVALID);
        invalid(
                () -> PromotionRules.validateTemplate(crossSeller(CouponType.SHIPPING_OFF, Bearer.PLATFORM)),
                PromotionError.PROMO_RULE_INVALID);
    }

    static CouponTemplateUpsertCommand crossSeller(CouponType type, Bearer bearer) {
        return new CouponTemplateUpsertCommand(
                null,
                null,
                1L,
                "T",
                type,
                CouponPurpose.MARKETING,
                type == CouponType.AMOUNT_OFF ? Money.usd("5") : null,
                null,
                null,
                null,
                null,
                new CouponValidity(ValidityType.RELATIVE, null, null, 30),
                null,
                1,
                Distribution.CLAIM,
                null,
                true,
                true,
                Money.usd("100"),
                null,
                bearer,
                1L,
                true);
    }

    @Test
    void templateValidation() {
        CouponValidity rel = new CouponValidity(ValidityType.RELATIVE, null, null, 30);
        CouponValidity fixed = new CouponValidity(ValidityType.FIXED, NOW, NOW.plusSeconds(86_400), null);
        Money b = Money.usd("100");
        CouponPurpose mk = CouponPurpose.MARKETING;
        Distribution c = Distribution.CLAIM;
        PromotionRules.validateTemplate(tpl(CouponType.AMOUNT_OFF, "5", null, null, "50", rel, b, mk, c, 10));
        PromotionRules.validateTemplate(tpl(CouponType.PERCENT_OFF, null, "10", "20", null, fixed, b, mk, c, null));
        PromotionRules.validateTemplate(tpl(CouponType.SHIPPING_OFF, null, null, null, null, rel, b, mk, c, null));
        PromotionRules.validateTemplate(
                tpl(CouponType.AMOUNT_OFF, "5", null, null, null, rel, null, CouponPurpose.COMPENSATION, null, null));
        PromotionError r = PromotionError.PROMO_RULE_INVALID;
        invalid(
                () -> PromotionRules.validateTemplate(
                        tpl(CouponType.AMOUNT_OFF, null, null, null, null, rel, b, mk, c, null)),
                r);
        invalid(
                () -> PromotionRules.validateTemplate(
                        tpl(CouponType.PERCENT_OFF, null, "100", null, null, rel, b, mk, c, null)),
                r);
        invalid(
                () -> PromotionRules.validateTemplate(
                        tpl(CouponType.PERCENT_OFF, null, "10", "0", null, rel, b, mk, c, null)),
                r);
        invalid(
                () -> PromotionRules.validateTemplate(
                        tpl(CouponType.SHIPPING_OFF, "0", null, null, null, rel, b, mk, c, null)),
                r);
        invalid(
                () -> PromotionRules.validateTemplate(
                        tpl(CouponType.AMOUNT_OFF, "5", null, null, "5", rel, b, mk, c, null)),
                r);
        invalid(
                () -> PromotionRules.validateTemplate(
                        tpl(CouponType.AMOUNT_OFF, "5", null, null, null, null, b, mk, c, null)),
                r);
        invalid(
                () -> PromotionRules.validateTemplate(tpl(
                        CouponType.AMOUNT_OFF,
                        "5",
                        null,
                        null,
                        null,
                        new CouponValidity(ValidityType.FIXED, NOW, NOW, null),
                        b,
                        mk,
                        c,
                        null)),
                r);
        invalid(
                () -> PromotionRules.validateTemplate(tpl(
                        CouponType.AMOUNT_OFF,
                        "5",
                        null,
                        null,
                        null,
                        new CouponValidity(ValidityType.RELATIVE, null, null, 0),
                        b,
                        mk,
                        c,
                        null)),
                r);
        invalid(
                () -> PromotionRules.validateTemplate(
                        tpl(CouponType.AMOUNT_OFF, "5", null, null, null, rel, b, mk, c, 0)),
                r);
        invalid(
                () -> PromotionRules.validateTemplate(
                        tpl(CouponType.AMOUNT_OFF, "5", null, null, null, rel, b, mk, null, null)),
                r);
        invalid(
                () -> PromotionRules.validateTemplate(
                        tpl(CouponType.AMOUNT_OFF, "5", null, null, null, rel, null, mk, c, null)),
                PromotionError.PROMO_BUDGET_REQUIRED);
        assertThat(PromoCodeAdmin.randomCode()).matches("[A-HJ-NP-Z2-9]{12}");
        assertThat(PromoCodeAdmin.downloadUrl("B1")).endsWith("/B1/codes.csv");
        assertThat(CouponDistributionAdmin.parseBuyers("[1,2]")).containsExactly(1L, 2L);
        assertThat(CouponDistributionAdmin.parseBuyers(null)).isEmpty();
    }

    @Test
    void displayStatusFollowsTime() {
        PromotionRow r = new PromotionRow();
        r.startAt = LocalDateTime.ofInstant(NOW.plusSeconds(60), ZoneOffset.UTC);
        assertThat(PromotionAdminService.displayStatus(PromotionStatus.ACTIVE, r, NOW))
                .isEqualTo(PromotionStatus.SCHEDULED);
        r.startAt = LocalDateTime.ofInstant(NOW.minusSeconds(60), ZoneOffset.UTC);
        r.endAt = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
        assertThat(PromotionAdminService.displayStatus(PromotionStatus.ACTIVE, r, NOW))
                .isEqualTo(PromotionStatus.ENDED);
        r.endAt = null;
        assertThat(PromotionAdminService.displayStatus(PromotionStatus.ACTIVE, r, NOW))
                .isEqualTo(PromotionStatus.ACTIVE);
        assertThat(PromotionAdminService.displayStatus(PromotionStatus.PAUSED, r, NOW))
                .isEqualTo(PromotionStatus.PAUSED);
    }

    // ---------------------------------------------------------------- 预算

    @Test
    void budgetAlertsAt80And100AndPauses() {
        PromotionMapper promotions = mock(PromotionMapper.class);
        CouponTemplateMapper templates = mock(CouponTemplateMapper.class);
        PromoCodeMapper codes = mock(PromoCodeMapper.class);
        ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
        BudgetLedger ledger = new BudgetLedger(promotions, templates, codes, events, CLOCK);

        assertThat(ledger.consume(BudgetRef.PROMOTION, 1L, BigDecimal.ZERO)).isTrue();
        when(promotions.addUsed(eq(1L), any(), any())).thenReturn(1);
        PromotionRow p = new PromotionRow();
        p.budget = new BigDecimal("100");
        p.usedAmount = new BigDecimal("100");
        p.currency = "USD";
        p.type = "ORDER_THRESHOLD";
        when(promotions.selectById(1L)).thenReturn(p);
        when(promotions.raiseAlert(eq(1L), anyInt(), any())).thenReturn(1);
        when(promotions.pause(eq(1L), any())).thenReturn(1);
        assertThat(ledger.consume(BudgetRef.PROMOTION, 1L, BigDecimal.TEN)).isTrue();
        verify(promotions).pause(eq(1L), any());

        when(templates.addUsed(eq(2L), any(), any())).thenReturn(0);
        assertThat(ledger.consume(BudgetRef.COUPON_TEMPLATE, 2L, BigDecimal.TEN))
                .isFalse();
        when(templates.addUsed(eq(3L), any(), any())).thenReturn(1);
        CouponTemplateRow t = new CouponTemplateRow();
        t.budget = new BigDecimal("100");
        t.usedAmount = new BigDecimal("85");
        t.currency = "USD";
        when(templates.selectById(3L)).thenReturn(t);
        when(templates.raiseAlert(eq(3L), eq(80), any())).thenReturn(1);
        assertThat(ledger.consume(BudgetRef.COUPON_TEMPLATE, 3L, BigDecimal.TEN))
                .isTrue();
        verify(templates, never()).pause(anyLong(), any());

        when(codes.addUsed(eq(4L), any(), any())).thenReturn(1);
        PromoCodeRow c = new PromoCodeRow();
        c.budget = null;
        c.usedAmount = BigDecimal.ONE;
        when(codes.selectById(4L)).thenReturn(c);
        assertThat(ledger.consume(BudgetRef.PROMO_CODE, 4L, BigDecimal.ONE)).isTrue();
        when(codes.addUsed(eq(5L), any(), any())).thenReturn(0);
        assertThat(ledger.consume(BudgetRef.PROMO_CODE, 5L, BigDecimal.ONE)).isFalse();
        when(promotions.addUsed(eq(6L), any(), any())).thenReturn(0);
        assertThat(ledger.consume(BudgetRef.PROMOTION, 6L, BigDecimal.ONE)).isFalse();

        ArgumentCaptor<Object> published = ArgumentCaptor.forClass(Object.class);
        verify(events, times(3)).publishEvent(published.capture());
        assertThat(published.getAllValues())
                .filteredOn(BudgetAlert.class::isInstance)
                .extracting(e -> ((BudgetAlert) e).percent())
                .containsExactly(100, 85);

        ledger.giveBack(BudgetRef.PROMOTION, 1L, BigDecimal.ONE);
        ledger.giveBack(BudgetRef.COUPON_TEMPLATE, 1L, BigDecimal.ONE);
        ledger.giveBack(BudgetRef.PROMO_CODE, 1L, BigDecimal.ONE);
        ledger.giveBack(BudgetRef.PROMO_CODE, 1L, BigDecimal.ZERO);
        verify(codes).subUsed(eq(1L), any(), any());
        // 归属类型已是枚举（BudgetRef），未知类型在编译期即被拒绝，不再需要运行时 IllegalArgumentException 分支
    }

    // ---------------------------------------------------------------- 到期任务与批次

    @Test
    void expiryJobExpiresAndRemindsOnce() {
        CouponMapper coupons = mock(CouponMapper.class);
        PromotionCatalog catalog = mock(PromotionCatalog.class);
        ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
        JobHeartbeat heartbeat = mock(JobHeartbeat.class);
        CouponExpiryJob job =
                new CouponExpiryJob(coupons, catalog, events, heartbeat, mock(PlatformTransactionManager.class), CLOCK);
        when(coupons.expireBatch(any(), anyInt())).thenReturn(2).thenReturn(0);
        CouponRow a = coupon(1L);
        CouponRow b = coupon(2L);
        when(coupons.expiringSoon(any(), any(), anyInt())).thenReturn(List.of(a, b));
        CouponTemplateRow t = new CouponTemplateRow();
        t.id = 9L;
        t.name = "Holiday";
        when(catalog.templatesById(any())).thenReturn(Map.of(9L, t));
        when(coupons.markExpiringNotified(eq(1L), any())).thenReturn(1);
        when(coupons.markExpiringNotified(eq(2L), any())).thenReturn(0);
        job.run();
        ArgumentCaptor<Object> e = ArgumentCaptor.forClass(Object.class);
        verify(events).publishEvent(e.capture());
        assertThat(((CouponExpiring) e.getValue()).name()).isEqualTo("Holiday");
        verify(heartbeat).success(CouponExpiryJob.NAME);
    }

    static CouponRow coupon(long id) {
        CouponRow c = new CouponRow();
        c.id = id;
        c.templateId = 9L;
        c.buyerId = 42L;
        c.validTo = LocalDateTime.ofInstant(NOW.plusSeconds(86_400), ZoneOffset.UTC);
        return c;
    }

    @Test
    void issueRunnerCountsIssuedAndSkipped() {
        CouponIssueBatchMapper batches = mock(CouponIssueBatchMapper.class);
        CouponTemplateMapper templates = mock(CouponTemplateMapper.class);
        PromotionCatalog catalog = mock(PromotionCatalog.class);
        CouponIssuer issuer = mock(CouponIssuer.class);
        IssueBatchRunner runner = new IssueBatchRunner(
                batches, templates, catalog, issuer, mock(PlatformTransactionManager.class), CLOCK);
        when(batches.start(eq("B1"), any(), any())).thenReturn(1);
        CouponIssueBatchRow b = new CouponIssueBatchRow();
        b.batchNo = "B1";
        b.templateId = 9L;
        b.buyerIds = "[1,2,3,4]";
        b.notify = true;
        when(batches.selectById("B1")).thenReturn(b);
        CouponTemplateRow t = new CouponTemplateRow();
        t.id = 9L;
        t.perUserLimit = 1;
        when(templates.selectById(9L)).thenReturn(t);
        when(catalog.heldByTemplate(eq(2L), anyList())).thenReturn(Map.of(9L, 1L));
        when(catalog.heldByTemplate(eq(1L), anyList())).thenReturn(Map.of());
        when(catalog.heldByTemplate(eq(3L), anyList())).thenReturn(Map.of());
        when(issuer.issue(any()))
                .thenReturn(new CouponRow())
                .thenThrow(new BizException(PromotionError.PROMO_TEMPLATE_EXHAUSTED));
        runner.run("B1", true);
        verify(batches).finish(eq("B1"), eq("DONE"), eq(1), eq(3), eq("TEMPLATE_EXHAUSTED"), any());
        when(batches.start(eq("B2"), any(), any())).thenReturn(0);
        runner.run("B2", false);
        verify(batches, never()).selectById("B2");
        // 独立事务模式：一个买家意外失败不拖垮批次，批次照常收尾并标出失败数；发放数以券表为准
        when(batches.start(eq("B3"), any(), any())).thenReturn(1);
        CouponIssueBatchRow b3 = new CouponIssueBatchRow();
        b3.batchNo = "B3";
        b3.templateId = 9L;
        b3.buyerIds = "[1,3]";
        b3.notify = false;
        when(batches.selectById("B3")).thenReturn(b3);
        when(batches.countIssued("B3")).thenReturn(1);
        IssueBatchRunner isolated = new IssueBatchRunner(batches, templates, catalog, issuer, txManager(), CLOCK);
        org.mockito.Mockito.reset(issuer);
        when(issuer.issue(any()))
                .thenThrow(new org.springframework.dao.CannotAcquireLockException("deadlock"))
                .thenReturn(new CouponRow());
        isolated.run("B3", false);
        verify(batches).finish(eq("B3"), eq("DONE"), eq(1), eq(1), eq("PARTIAL_ERROR:1"), any());
        when(batches.selectList(any())).thenReturn(List.of(b));
        assertThat(runner.pending(5)).containsExactly("B1");
        IssueBatchJob job = new IssueBatchJob(runner, mock(JobHeartbeat.class));
        job.runPending();
    }

    /** 回调直接执行的事务管理器（单测里不需要真实事务）。 */
    static PlatformTransactionManager txManager() {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any()))
                .thenReturn(new org.springframework.transaction.support.SimpleTransactionStatus());
        return tm;
    }

    @Test
    void newBuyersDegradeToNotNew() {
        @SuppressWarnings("unchecked")
        ObjectProvider<CustomerLifecycleApi> none = mock(ObjectProvider.class);
        assertThat(new NewBuyers(none).isNew(1L)).isFalse();
        assertThat(new NewBuyers(none).isNew(null)).isFalse();
        CustomerLifecycleApi api = mock(CustomerLifecycleApi.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<CustomerLifecycleApi> some = mock(ObjectProvider.class);
        when(some.getIfAvailable()).thenReturn(api);
        when(api.get(1L))
                .thenReturn(new CustomerLifecycleApi.CustomerLifecycleView(1L, CustomerStage.NEW, null, null, 0));
        when(api.get(2L)).thenThrow(new IllegalStateException("down"));
        assertThat(new NewBuyers(some).isNew(1L)).isTrue();
        assertThat(new NewBuyers(some).isNew(2L)).isFalse();
    }

    @Test
    void supportConversions() {
        assertThat(PromoSupport.instant(null)).isNull();
        assertThat(PromoSupport.ldt(null)).isNull();
        assertThat(PromoSupport.money(null, "USD")).isNull();
        assertThat(PromoSupport.amount(null)).isNull();
        assertThat(PromoSupport.write(null)).isNull();
        assertThat(PromoSupport.readList(null)).isEmpty();
        assertThat(PromoSupport.readList("[{\"key\":\"A\",\"amount\":\"1.00\"}]"))
                .hasSize(1);
        assertThat(PromoSupport.scope(null)).isEqualTo(PromoSupport.ALL);
        CouponTemplateRow t = new CouponTemplateRow();
        t.validityType = "RELATIVE";
        assertThat(PromoSupport.window(t, NOW)[1]).isEqualTo(NOW.plusSeconds(30L * 86_400));
        t.purpose = "COMPENSATION";
        t.budget = BigDecimal.TEN;
        assertThat(PromoSupport.templateBudgetRemaining(t)).isNull();
        assertThat(BuyerCouponService.validityText(t)).isEqualTo("Valid for 30 days after claiming");
        assertThat(BuyerCouponService.validityText(t, true)).isEqualTo("领取后 30 天内有效");
        t.validityType = "FIXED";
        assertThat(BuyerCouponService.validityText(t)).isEqualTo("No expiration");
        assertThat(BuyerCouponService.validityText(t, true)).isEqualTo("长期有效");
        t.validTo = LocalDateTime.of(2026, 12, 31, 8, 0);
        assertThat(BuyerCouponService.validityText(t)).isEqualTo("Valid until Dec 31, 2026");
        assertThat(BuyerCouponService.validityText(t, true)).isEqualTo("有效期至 2026年12月31日");
        PromotionRow fs = new PromotionRow();
        fs.type = "FREE_SHIPPING";
        fs.rules = "{\"threshold\":{\"amount\":35,\"currency\":\"USD\"},\"shippingMethods\":[]}";
        assertThat(BuyerCouponService.tagText(fs)).isEqualTo("Free shipping on $35+");
        fs.rules = "{\"threshold\":{\"amount\":0,\"currency\":\"USD\"}}";
        assertThat(BuyerCouponService.tagText(fs)).isEqualTo("Free shipping");
        PromotionRow th = new PromotionRow();
        th.type = "ORDER_THRESHOLD";
        th.name = "N";
        th.rules =
                "{\"tiers\":[{\"threshold\":{\"amount\":100,\"currency\":\"USD\"},\"discount\":{\"amount\":15,\"currency\":\"USD\"}},"
                        + "{\"threshold\":{\"amount\":50,\"currency\":\"USD\"},\"discount\":{\"amount\":5.5,\"currency\":\"USD\"}}]}";
        assertThat(BuyerCouponService.tagText(th)).isEqualTo("Save $5.50 on $50+, Save $15 on $100+");
        th.rules = "{\"tiers\":[]}";
        assertThat(BuyerCouponService.tagText(th)).isEqualTo("N");
        assertThat(BuyerCouponService.scopeText(PromoSupport.ALL)).isEqualTo("Sitewide");
        assertThat(BuyerCouponService.scopeText(new com.yuanyuan.promotion.api.ScopeRule(
                        null, null, null, null, null, java.util.Set.of(1L), null, null, null, false, true)))
                .isEqualTo("Sitewide, some exclusions apply");
        assertThat(BuyerCouponService.scopeText(new com.yuanyuan.promotion.api.ScopeRule(
                        null, java.util.Set.of(1L), null, null, null, null, null, null, null, false, true)))
                .isEqualTo("Selected items");
        // 中国站中文（cn-#57）
        assertThat(BuyerCouponService.scopeText(PromoSupport.ALL, true)).isEqualTo("全场通用");
        assertThat(BuyerCouponService.scopeText(
                        new com.yuanyuan.promotion.api.ScopeRule(
                                null, null, null, null, null, java.util.Set.of(1L), null, null, null, false, true),
                        true))
                .isEqualTo("全场通用（部分商品除外）");
        assertThat(BuyerCouponService.scopeText(
                        new com.yuanyuan.promotion.api.ScopeRule(
                                null, java.util.Set.of(1L), null, null, null, null, null, null, null, false, true),
                        true))
                .isEqualTo("指定商品可用");
        Function<String, String> n = PromoCodeService::normalize;
        assertThat(n.apply(" save10 ")).isEqualTo("SAVE10");
        assertThat(n.apply(null)).isEmpty();
    }
}
