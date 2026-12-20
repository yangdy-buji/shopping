package com.yuanyuan.promotion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.promotion.api.Bearer;
import com.yuanyuan.promotion.api.CouponPurpose;
import com.yuanyuan.promotion.api.CouponSource;
import com.yuanyuan.promotion.api.CouponStatus;
import com.yuanyuan.promotion.api.CouponType;
import com.yuanyuan.promotion.api.LineType;
import com.yuanyuan.promotion.api.PromoKind;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import com.yuanyuan.promotion.api.PromotionCalcApi.LockCommand;
import com.yuanyuan.promotion.api.PromotionCalcApi.QuoteLine;
import com.yuanyuan.promotion.api.PromotionCalcApi.QuoteRequest;
import com.yuanyuan.promotion.api.PromotionError;
import com.yuanyuan.promotion.api.PromotionType;
import com.yuanyuan.promotion.api.QuoteMode;
import com.yuanyuan.promotion.api.ScopeRule;
import com.yuanyuan.promotion.api.ThresholdRules;
import com.yuanyuan.promotion.api.Tier;
import com.yuanyuan.promotion.domain.BudgetRef;
import com.yuanyuan.promotion.domain.CouponCandidate;
import com.yuanyuan.promotion.domain.PromoCodeValidator;
import com.yuanyuan.promotion.domain.PromotionRule;
import com.yuanyuan.promotion.infrastructure.CouponMapper;
import com.yuanyuan.promotion.infrastructure.CouponRow;
import com.yuanyuan.promotion.infrastructure.CouponTemplateMapper;
import com.yuanyuan.promotion.infrastructure.CouponTemplateRow;
import com.yuanyuan.promotion.infrastructure.IdentityCounterMapper;
import com.yuanyuan.promotion.infrastructure.PromoCodeMapper;
import com.yuanyuan.promotion.infrastructure.PromotionOrderLockMapper;
import com.yuanyuan.promotion.infrastructure.PromotionOrderLockRow;
import com.yuanyuan.promotion.infrastructure.PromotionRefundMapper;
import com.yuanyuan.promotion.infrastructure.PromotionUsageMapper;
import com.yuanyuan.promotion.infrastructure.PromotionUsageRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

/** 占用状态机与退款分支（mock 数据层；金额计算由引擎测试覆盖）。 */
class PromotionCalcServiceTest {

    static final Instant NOW = Instant.parse("2026-12-10T18:00:00Z");
    static final LocalDateTime NOW_LDT = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
    static final ScopeRule ALL = PromoSupport.ALL;

    final PromotionCatalog catalog = mock(PromotionCatalog.class);
    final PromoCodeValidator promoCodes = mock(PromoCodeValidator.class);
    final NewBuyers newBuyers = mock(NewBuyers.class);
    final BudgetLedger budgets = mock(BudgetLedger.class);
    final CouponIssuer issuer = mock(CouponIssuer.class);
    final PromotionOrderLockMapper locks = mock(PromotionOrderLockMapper.class);
    final PromotionUsageMapper usages = mock(PromotionUsageMapper.class);
    final CouponMapper coupons = mock(CouponMapper.class);
    final CouponTemplateMapper templates = mock(CouponTemplateMapper.class);
    final PromoCodeMapper codes = mock(PromoCodeMapper.class);
    final IdentityCounterMapper identities = mock(IdentityCounterMapper.class);
    final PromotionRefundMapper refunds = mock(PromotionRefundMapper.class);
    final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    final AtomicLong seq = new AtomicLong(100);
    final IdGenerator ids = seq::incrementAndGet;
    final PromotionCalcService service = new PromotionCalcService(
            catalog,
            promoCodes,
            newBuyers,
            budgets,
            issuer,
            locks,
            usages,
            coupons,
            templates,
            codes,
            identities,
            refunds,
            ids,
            events,
            Clock.fixed(NOW, ZoneOffset.UTC));

    static QuoteLine line(String amount) {
        return new QuoteLine(
                "A",
                1L,
                10L,
                1L,
                7L,
                null,
                LineType.GOODS,
                null,
                FulfillmentType.PHYSICAL,
                false,
                false,
                Quantity.ONE,
                Money.usd(amount),
                Set.of());
    }

    static QuoteRequest req(Long buyer, String code) {
        return new QuoteRequest(
                QuoteMode.SUBMIT,
                buyer,
                "USD",
                NOW,
                List.of(line("100.00")),
                List.of(),
                null,
                code,
                null,
                new PromotionCalcApi.ClientContext("dev", "1.1.1.1"),
                Set.of());
    }

    static PromotionRule promo() {
        return new PromotionRule(
                5L,
                1L,
                PromotionType.ORDER_THRESHOLD,
                "P",
                ALL,
                new ThresholdRules(List.of(new Tier(Money.usd("50"), Money.usd("10")))),
                null,
                true,
                Bearer.PLATFORM,
                0,
                1,
                null);
    }

    static CouponCandidate coupon(Long id, Long codeId, CouponPurpose purpose, String lockedBy) {
        return new CouponCandidate(
                id,
                9L,
                codeId,
                1L,
                "C",
                CouponType.AMOUNT_OFF,
                Money.usd("5"),
                null,
                null,
                Money.zero(),
                ALL,
                true,
                Bearer.PLATFORM,
                purpose,
                NOW.minusSeconds(60),
                NOW.plusSeconds(86_400),
                lockedBy == null ? CouponStatus.AVAILABLE : CouponStatus.LOCKED,
                lockedBy,
                1,
                null,
                true);
    }

    static CouponTemplateRow template(String audience, String purpose, Boolean returnOnRefund) {
        CouponTemplateRow t = new CouponTemplateRow();
        t.id = 9L;
        t.audience = audience;
        t.purpose = purpose;
        t.perUserLimit = 1;
        t.returnOnRefund = returnOnRefund;
        return t;
    }

    void stage(List<PromotionRule> promos, List<CouponCandidate> held, CouponTemplateRow t) {
        when(catalog.active(any(), any())).thenReturn(promos);
        when(catalog.buyerCoupons(any(), any())).thenReturn(held);
        when(catalog.templatesById(any())).thenReturn(t == null ? Map.of() : Map.of(9L, t));
        when(catalog.facts(any(), any())).thenReturn(Map.of());
        when(budgets.consume(any(), anyLong(), any())).thenReturn(true);
        when(coupons.lock(anyLong(), anyLong(), anyString(), any())).thenReturn(1);
        when(locks.insertLocked(anyString(), any(), any(), anyString(), any())).thenReturn(1);
    }

    static PromotionOrderLockRow lockRow(String status, LocalDateTime tombstone) {
        PromotionOrderLockRow r = new PromotionOrderLockRow();
        r.status = status;
        r.tombstoneUntil = tombstone;
        r.version = 1;
        return r;
    }

    // ---------------------------------------------------------------- quote 装载

    @Test
    void newBuyerCouponsAndDisplayTemplates() {
        CouponTemplateRow newOnly = template("{\"newBuyerOnly\":true}", "MARKETING", true);
        stage(
                List.of(),
                List.of(coupon(1L, null, CouponPurpose.MARKETING, null), coupon(2L, null, null, "P-own")),
                newOnly);
        when(newBuyers.isNew(42L)).thenReturn(false);
        PromotionCalcApi.QuoteResult r = service.quote(req(42L, null));
        // 非新客：新人券（未锁定）不参与；被本单锁定的仍在候选里
        assertThat(r.couponOptions())
                .extracting(PromotionCalcApi.CouponOption::couponId)
                .containsExactly(2L);

        CouponTemplateRow claimable = template(null, "MARKETING", true);
        claimable.id = 20L;
        claimable.name = "T";
        claimable.sellerId = 1L;
        claimable.purpose = "MARKETING";
        claimable.type = "AMOUNT_OFF";
        claimable.faceValue = new BigDecimal("3");
        claimable.threshold = BigDecimal.ZERO;
        claimable.currency = "USD";
        claimable.validityType = "RELATIVE";
        claimable.bearer = "PLATFORM";
        claimable.stackWithThreshold = true;
        CouponTemplateRow heldTpl = template(null, "MARKETING", true);
        heldTpl.id = 21L;
        CouponTemplateRow newTpl = template("{\"newBuyerOnly\":true}", "MARKETING", true);
        newTpl.id = 22L;
        when(catalog.buyerCoupons(any(), any())).thenReturn(List.of());
        when(catalog.claimableTemplates(any())).thenReturn(List.of(claimable, heldTpl, newTpl));
        when(catalog.heldByTemplate(any(), any())).thenReturn(Map.of(21L, 1L));
        PromotionCalcApi.QuoteResult display = service.quote(
                new QuoteRequest(QuoteMode.DISPLAY, 42L, null, null, null, null, null, " ", null, null, null));
        // 无行：可领模板只作为不在范围的候选
        assertThat(display.couponOptions())
                .singleElement()
                .satisfies(o -> assertThat(o.usable()).isFalse());
        PromotionCalcApi.QuoteResult display2 = service.quote(new QuoteRequest(
                QuoteMode.DISPLAY, 42L, "USD", NOW, List.of(line("10.00")), null, null, null, null, null, null));
        assertThat(display2.couponOptions())
                .extracting(PromotionCalcApi.CouponOption::templateId)
                .containsExactly(20L);

        // 优惠码：有效进入候选，无效只带提示
        when(promoCodes.validate(eq("GOOD"), any(), anyString(), any()))
                .thenReturn(new PromoCodeValidator.CodeCheck(
                        new PromotionCalcApi.PromoCodeOutcome("GOOD", true, "ok"),
                        coupon(null, 77L, CouponPurpose.MARKETING, null)));
        when(promoCodes.validate(eq("BAD"), any(), any(), any()))
                .thenReturn(new PromoCodeValidator.CodeCheck(
                        new PromotionCalcApi.PromoCodeOutcome("BAD", false, "no"), null));
        assertThat(service.quote(req(42L, "GOOD")).applied())
                .anyMatch(a -> a.refType().equals("PROMO_CODE"));
        QuoteRequest noClient = new QuoteRequest(
                QuoteMode.CONFIRM,
                42L,
                "USD",
                NOW,
                List.of(line("100.00")),
                List.of(),
                null,
                "BAD",
                null,
                null,
                Set.of());
        assertThat(service.quote(noClient).promoCode().valid()).isFalse();
    }

    // ---------------------------------------------------------------- lock 状态机

    @Test
    void lockReplayAbortRelockAndMismatch() {
        stage(List.of(promo()), List.of(), null);
        when(locks.find("P1")).thenReturn(lockRow("LOCKED", null));
        service.lock(new LockCommand("P1", req(42L, null), Money.usd("99")));
        verify(locks, never()).insertLocked(eq("P1"), any(), any(), anyString(), any());

        when(locks.find("P2")).thenReturn(lockRow("RELEASED", NOW_LDT.plusDays(1)));
        assertThatThrownBy(() -> service.lock(new LockCommand("P2", req(42L, null), Money.usd("10"))))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(PromotionError.PROMO_ORDER_ABORTED.code()));

        when(locks.find("P3")).thenReturn(lockRow("RELEASED", NOW_LDT.minusDays(1)));
        when(locks.relock(eq("P3"), anyInt(), any(), any(), any())).thenReturn(1);
        service.lock(new LockCommand("P3", req(42L, null), Money.usd("10")));
        verify(usages).deleteReleased("P3");
        verify(usages).insert(any(PromotionUsageRow.class));

        when(locks.find("P4")).thenReturn(lockRow("RELEASED", null));
        when(locks.relock(eq("P4"), anyInt(), any(), any(), any())).thenReturn(0);
        assertThatThrownBy(() -> service.lock(new LockCommand("P4", req(42L, null), null)))
                .isInstanceOf(BizException.class);

        assertThatThrownBy(() -> service.lock(new LockCommand("P5", req(42L, null), Money.usd("9"))))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(PromotionError.PROMO_QUOTE_CHANGED.code()));

        when(locks.insertLocked(eq("P6"), any(), any(), anyString(), any())).thenReturn(0);
        service.lock(new LockCommand("P6", req(42L, null), Money.usd("10")));
        verify(usages, org.mockito.Mockito.times(1)).insert(any(PromotionUsageRow.class));

        // 预算不足
        when(budgets.consume(eq(BudgetRef.PROMOTION), anyLong(), any())).thenReturn(false);
        assertThatThrownBy(() -> service.lock(new LockCommand("P7", req(null, null), Money.usd("10"))))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(PromotionError.PROMO_LOCK_FAILED.code()));
    }

    @Test
    void lockCouponBranches() {
        CouponTemplateRow newOnly = template("{\"newBuyerOnly\":true}", "MARKETING", true);
        stage(List.of(), List.of(coupon(3L, null, CouponPurpose.MARKETING, null)), newOnly);
        when(newBuyers.isNew(42L)).thenReturn(true);
        when(issuer.keys(eq(42L), any())).thenReturn(List.<String[]>of(new String[] {"ACCOUNT", "h1"}));
        when(identities.insertQuota(anyString(), anyString(), anyString(), any()))
                .thenReturn(1);
        service.lock(new LockCommand("C1", req(42L, null), Money.usd("5")));
        verify(identities).insertQuota("ACCOUNT", "h1", "C1", NOW_LDT);

        // 名额被其他父单占用
        when(identities.insertQuota(anyString(), anyString(), eq("C2"), any())).thenReturn(0);
        when(identities.quotaOwner("ACCOUNT", "h1")).thenReturn("OTHER");
        assertThatThrownBy(() -> service.lock(new LockCommand("C2", req(42L, null), Money.usd("5"))))
                .isInstanceOf(BizException.class);
        // 名额就是本单（重放）
        when(identities.insertQuota(anyString(), anyString(), eq("C3"), any())).thenReturn(0);
        when(identities.quotaOwner("ACCOUNT", "h1")).thenReturn("C3");
        service.lock(new LockCommand("C3", req(42L, null), Money.usd("5")));

        // 券已被锁
        when(coupons.lock(eq(3L), anyLong(), eq("C4"), any())).thenReturn(0);
        assertThatThrownBy(() -> service.lock(new LockCommand("C4", req(42L, null), Money.usd("5"))))
                .isInstanceOf(BizException.class);
        // 模板预算不足
        when(budgets.consume(eq(BudgetRef.COUPON_TEMPLATE), anyLong(), any())).thenReturn(false);
        assertThatThrownBy(() -> service.lock(new LockCommand("C5", req(42L, null), Money.usd("5"))))
                .isInstanceOf(BizException.class);

        // 赔付券不占营销预算
        stage(
                List.of(),
                List.of(coupon(4L, null, CouponPurpose.COMPENSATION, null)),
                template(null, "COMPENSATION", true));
        when(budgets.consume(eq(BudgetRef.COUPON_TEMPLATE), anyLong(), any())).thenReturn(false);
        service.lock(new LockCommand("C6", req(42L, null), Money.usd("5")));
    }

    @Test
    void lockPromoCodeBranches() {
        CouponCandidate codeCandidate = coupon(null, 77L, null, null);
        stage(List.of(), List.of(), template(null, "MARKETING", true));
        when(promoCodes.validate(eq("C"), any(), any(), any()))
                .thenReturn(new PromoCodeValidator.CodeCheck(
                        new PromotionCalcApi.PromoCodeOutcome("C", true, "ok"), codeCandidate));
        CouponRow issued = new CouponRow();
        issued.id = 555L;
        when(issuer.issue(any())).thenReturn(issued);
        when(codes.redeem(eq(77L), any())).thenReturn(1);
        service.lock(new LockCommand("K1", req(42L, "C"), Money.usd("5")));
        verify(issuer).issue(any());
        // 兑换次数用尽
        when(codes.redeem(eq(77L), any())).thenReturn(0);
        assertThatThrownBy(() -> service.lock(new LockCommand("K2", req(42L, "C"), Money.usd("5"))))
                .isInstanceOf(BizException.class);
        // 游客不能用券
        assertThatThrownBy(() -> service.lock(new LockCommand("K3", req(null, "C"), Money.usd("5"))))
                .isInstanceOf(BizException.class);
        // 码预算不足
        when(codes.redeem(eq(77L), any())).thenReturn(1);
        when(budgets.consume(eq(BudgetRef.PROMO_CODE), anyLong(), any())).thenReturn(false);
        assertThatThrownBy(() -> service.lock(new LockCommand("K4", req(42L, "C"), Money.usd("5"))))
                .isInstanceOf(BizException.class);
        service.dropGift("K1", "g");
        assertThat(service.checkGiftReturn(new PromotionCalcApi.GiftReturnQuery("K1", List.of()))
                        .items())
                .isEmpty();
    }

    // ---------------------------------------------------------------- 付款复核

    static PromotionUsageRow usage(
            long id, String refType, Long refId, Long templateId, Long codeId, String purpose, String status) {
        PromotionUsageRow u = new PromotionUsageRow();
        u.id = id;
        u.refType = refType;
        u.refId = refId;
        u.templateId = templateId;
        u.codeId = codeId;
        u.purpose = purpose;
        u.status = status;
        u.amount = new BigDecimal("5.00");
        u.buyerId = 42L;
        return u;
    }

    @Test
    void identityCheckBranches() {
        assertThat(service.checkIdentityOnPay("X", " ").allowed()).isTrue();
        when(usages.selectList(any())).thenReturn(List.of(usage(1, "PROMOTION", 5L, null, null, null, "LOCKED")));
        assertThat(service.checkIdentityOnPay("X", "fp").allowed()).isTrue();

        CouponTemplateRow comp = template(null, "COMPENSATION", true);
        comp.id = 8L;
        CouponTemplateRow newOnly = template("{\"newBuyerOnly\":true}", "MARKETING", true);
        newOnly.perUserLimit = null;
        when(usages.selectList(any()))
                .thenReturn(List.of(
                        usage(1, "COUPON", 3L, 9L, null, "MARKETING", "LOCKED"),
                        usage(2, "COUPON", 4L, 8L, null, "COMPENSATION", "LOCKED"),
                        usage(3, "COUPON", 6L, 99L, null, "MARKETING", "LOCKED")));
        when(catalog.templatesById(any())).thenReturn(Map.of(9L, newOnly, 8L, comp));
        // 名额被其他父单占用
        when(identities.quotaOwner(eq("PAYMENT"), anyString())).thenReturn("OTHER");
        PromotionCalcApi.IdentityCheckResult denied = service.checkIdentityOnPay("X", "fp");
        assertThat(denied.allowed()).isFalse();
        assertThat(denied.refIds()).containsExactly(3L);
        // 计数已满且不是本券
        when(identities.quotaOwner(eq("PAYMENT"), anyString())).thenReturn("X");
        when(identities.claimCount(eq(9L), eq("PAYMENT"), anyString())).thenReturn(1);
        when(identities.lastCoupon(eq(9L), eq("PAYMENT"), anyString())).thenReturn(77L);
        assertThat(service.checkIdentityOnPay("X", "fp").allowed()).isFalse();
        // 本券已计入（重放）：通过且不重复计数，补占名额
        when(identities.lastCoupon(eq(9L), eq("PAYMENT"), anyString())).thenReturn(3L);
        assertThat(service.checkIdentityOnPay("X", "fp").allowed()).isTrue();
        verify(identities, never()).incClaim(anyLong(), anyString(), anyString(), anyInt(), anyLong(), any());
        verify(identities).insertQuota(eq("PAYMENT"), anyString(), eq("X"), any());
        // 首次：计数
        when(identities.claimCount(eq(9L), eq("PAYMENT"), anyString())).thenReturn(null);
        when(identities.lastCoupon(eq(9L), eq("PAYMENT"), anyString())).thenReturn(null);
        when(identities.quotaOwner(eq("PAYMENT"), anyString())).thenReturn(null);
        when(identities.insertQuota(eq("PAYMENT"), anyString(), eq("X"), any())).thenReturn(1);
        when(identities.incClaim(eq(9L), eq("PAYMENT"), anyString(), anyInt(), eq(3L), any()))
                .thenReturn(1);
        assertThat(service.checkIdentityOnPay("X", "fp").allowed()).isTrue();
        verify(identities).incClaim(eq(9L), eq("PAYMENT"), anyString(), anyInt(), eq(3L), any());
    }

    /** 全局 review 2026-12-19 C-01：计数行先锁再校验，计数带真实限额；名额并发被别的父单占走时拒绝且不计数。 */
    @Test
    void identityCheckLocksCounterAndEnforcesLimit() {
        CouponTemplateRow newOnly = template("{\"newBuyerOnly\":true}", "MARKETING", true);
        newOnly.perUserLimit = 2;
        when(usages.selectList(any())).thenReturn(List.of(usage(1, "COUPON", 3L, 9L, null, "MARKETING", "LOCKED")));
        when(catalog.templatesById(any())).thenReturn(Map.of(9L, newOnly));
        when(identities.claimCount(eq(9L), eq("PAYMENT"), anyString())).thenReturn(1);
        when(identities.lastCoupon(eq(9L), eq("PAYMENT"), anyString())).thenReturn(77L);

        // 名额没插进去、归属是别的父单：拒绝，计数不动
        when(identities.insertQuota(eq("PAYMENT"), anyString(), eq("X"), any())).thenReturn(0);
        when(identities.quotaOwner(eq("PAYMENT"), anyString())).thenReturn(null, "OTHER");
        PromotionCalcApi.IdentityCheckResult lost = service.checkIdentityOnPay("X", "fp");
        assertThat(lost.allowed()).isFalse();
        assertThat(lost.refIds()).containsExactly(3L);
        verify(identities, never()).incClaim(anyLong(), anyString(), anyString(), anyInt(), anyLong(), any());

        // 占到名额：先建行、锁行，再按模板的真实限额计数
        when(identities.insertQuota(eq("PAYMENT"), anyString(), eq("X"), any())).thenReturn(1);
        when(identities.quotaOwner(eq("PAYMENT"), anyString())).thenReturn(null);
        when(identities.incClaim(eq(9L), eq("PAYMENT"), anyString(), eq(2), eq(3L), any()))
                .thenReturn(1);
        assertThat(service.checkIdentityOnPay("X", "fp").allowed()).isTrue();
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(identities);
        order.verify(identities).ensureClaim(eq(9L), eq("PAYMENT"), anyString(), any());
        order.verify(identities).lockClaim(eq(9L), eq("PAYMENT"), anyString());
        order.verify(identities).incClaim(eq(9L), eq("PAYMENT"), anyString(), eq(2), eq(3L), any());

        // 条件更新没有命中（锁外被改）：抛错回滚，不放行
        when(identities.incClaim(eq(9L), eq("PAYMENT"), anyString(), eq(2), eq(3L), any()))
                .thenReturn(0);
        assertThatThrownBy(() -> service.checkIdentityOnPay("X", "fp")).isInstanceOf(IllegalStateException.class);
    }

    /** 一单里两张同模板的券：限领 1 时第二张不通过（原先两张各自通过、计数加到 2）。 */
    @Test
    void identityCheckCountsSameTemplateTwiceWithinOneOrder() {
        CouponTemplateRow t = template(null, "MARKETING", true);
        t.perUserLimit = 1;
        when(usages.selectList(any()))
                .thenReturn(List.of(
                        usage(1, "COUPON", 3L, 9L, null, "MARKETING", "LOCKED"),
                        usage(2, "COUPON", 4L, 9L, null, "MARKETING", "LOCKED")));
        when(catalog.templatesById(any())).thenReturn(Map.of(9L, t));
        PromotionCalcApi.IdentityCheckResult r = service.checkIdentityOnPay("X", "fp");
        assertThat(r.allowed()).isFalse();
        assertThat(r.refIds()).containsExactly(4L);
        verify(identities, never()).incClaim(anyLong(), anyString(), anyString(), anyInt(), anyLong(), any());
    }

    // ---------------------------------------------------------------- 核销、释放、查询

    @Test
    void markUsedReleaseAndUsage() {
        when(usages.selectList(any()))
                .thenReturn(List.of(
                        usage(1, "COUPON", 3L, 9L, null, "MARKETING", "LOCKED"),
                        usage(2, "PROMOTION", 5L, null, null, null, "LOCKED"),
                        usage(3, "COUPON", 4L, 9L, null, "MARKETING", "LOCKED")));
        when(usages.transit(eq(1L), any(), any(), any())).thenReturn(1);
        when(usages.transit(eq(2L), any(), any(), any())).thenReturn(1);
        when(usages.transit(eq(3L), any(), any(), any())).thenReturn(0);
        service.markUsed("M1");
        verify(coupons).use(eq(3L), eq("M1"), any(), any());
        verify(coupons, never()).use(eq(4L), anyString(), any(), any());
        verify(identities).useQuota("M1", NOW_LDT);

        when(usages.selectList(any()))
                .thenReturn(List.of(
                        usage(1, "COUPON", 3L, 9L, null, "MARKETING", "LOCKED"),
                        usage(2, "PROMOTION", 5L, null, null, null, "LOCKED"),
                        usage(3, "COUPON", 4L, 9L, null, "MARKETING", "LOCKED"),
                        usage(4, "COUPON", 6L, 9L, 77L, "MARKETING", "LOCKED"),
                        usage(5, "COUPON", 7L, 9L, 78L, "MARKETING", "LOCKED"),
                        usage(6, "COUPON", 8L, 1L, null, "COMPENSATION", "LOCKED")));
        when(usages.transit(eq(4L), any(), any(), any())).thenReturn(1);
        when(usages.transit(eq(5L), any(), any(), any())).thenReturn(1);
        when(usages.transit(eq(6L), any(), any(), any())).thenReturn(1);
        when(coupons.voidLocked(eq(6L), anyString(), anyString(), any())).thenReturn(1);
        when(coupons.voidLocked(eq(7L), anyString(), anyString(), any())).thenReturn(0);
        service.release("M1");
        verify(coupons).release(eq(3L), eq("M1"), any());
        verify(budgets).giveBack(eq(BudgetRef.PROMOTION), eq(5L), any());
        verify(identities).undoClaim(9L, 6L, NOW_LDT);
        verify(templates).decIssued(9L, NOW_LDT);
        verify(codes).unredeem(77L, NOW_LDT);
        verify(codes).unredeem(78L, NOW_LDT);
        verify(budgets, never()).giveBack(eq(BudgetRef.COUPON_TEMPLATE), eq(1L), any());
        verify(identities).releaseQuota("M1");

        assertThat(service.getUsage("N").status()).isEqualTo("NONE");
        when(locks.find("L")).thenReturn(lockRow("LOCKED", null));
        assertThat(service.getUsage("L").aborted()).isFalse();
        when(locks.find("R")).thenReturn(lockRow("RELEASED", null));
        assertThat(service.getUsage("R").aborted()).isFalse();
    }

    // ---------------------------------------------------------------- 退款

    @Test
    void refundBranches() {
        when(refunds.insertRefund(eq("DUP"), anyString(), anyBool(), any())).thenReturn(0);
        service.onRefund(new PromotionCalcApi.RefundNotice("P", "DUP", true, List.of(), "self.vsmall.2c"));
        verify(usages, never()).selectList(any());

        when(refunds.insertRefund(eq("A1"), anyString(), anyBool(), any())).thenReturn(1);
        when(usages.selectList(any())).thenReturn(List.of());
        service.onRefund(new PromotionCalcApi.RefundNotice("P", "A1", true, null, "self.vsmall.2c"));

        when(refunds.insertRefund(eq("A2"), anyString(), anyBool(), any())).thenReturn(1);
        List<PromotionUsageRow> rows = new ArrayList<>(List.of(
                usage(1, "COUPON", 3L, 9L, null, "MARKETING", "USED"),
                usage(2, "COUPON", 600L, 9L, 77L, "MARKETING", "USED"),
                usage(3, "PROMOTION", 5L, null, null, null, "USED"),
                usage(4, "COUPON", 4L, 9L, null, "MARKETING", "RELEASED"),
                usage(5, "COUPON", 6L, 10L, null, "MARKETING", "USED"),
                usage(6, "COUPON", 7L, 11L, null, "MARKETING", "USED")));
        when(usages.selectList(any())).thenReturn(rows);
        CouponTemplateRow noReturn = template(null, "MARKETING", false);
        noReturn.id = 10L;
        when(catalog.templatesById(any())).thenReturn(Map.of(9L, template(null, "MARKETING", true), 10L, noReturn));
        when(coupons.returnAfterRefund(eq(3L), anyString(), any())).thenReturn(1);
        when(coupons.returnAfterRefund(eq(600L), anyString(), any())).thenReturn(0);
        service.onRefund(new PromotionCalcApi.RefundNotice(
                "P",
                "A2",
                true,
                List.of(
                        new PromotionCalcApi.LineAllocation(
                                "x", PromoKind.COUPON, null, 3L, Money.usd("1.00"), null, null),
                        new PromotionCalcApi.LineAllocation(
                                "x", PromoKind.COUPON, null, 77L, Money.usd("0.50"), null, null),
                        new PromotionCalcApi.LineAllocation(
                                "x", PromoKind.ORDER_PROMO, null, null, Money.usd("0.50"), null, null),
                        new PromotionCalcApi.LineAllocation("x", PromoKind.ORDER_PROMO, null, 5L, null, null, null)),
                "self.vsmall.2c"));
        verify(usages).addRefunded(eq(1L), eq(new BigDecimal("1.00")), any());
        verify(usages).addRefunded(eq(2L), eq(new BigDecimal("0.50")), any());
        verify(usages).transit(eq(1L), eq("USED"), eq("RETURNED"), any());
        verify(usages, never()).transit(eq(2L), anyString(), anyString(), any());
        verify(coupons, never()).returnAfterRefund(eq(6L), anyString(), any());
        verify(coupons, never()).returnAfterRefund(eq(7L), anyString(), any());

        when(refunds.insertRefund(eq("A3"), anyString(), anyBool(), any())).thenReturn(1);
        service.onRefund(new PromotionCalcApi.RefundNotice("P", "A3", false, List.of(), "self.vsmall.2c"));
        verify(coupons, never()).returnAfterRefund(eq(4L), anyString(), any());
    }

    /** 检查表 D5（变更 iteration-4 #400）：赔付券部分退款补发等额赔付券；整单退完且模板返还时返还原券、不补发；此前补发过的整单退完改为补发。 */
    @Test
    void compensationCouponIsReissuedForTheRefundedPortion() {
        CouponTemplateRow comp = template(null, "COMPENSATION", true);
        comp.id = 1L;
        when(catalog.templatesById(any())).thenReturn(Map.of(1L, comp));
        CouponRow original = new CouponRow();
        original.id = 8L;
        original.validFrom = NOW_LDT.minusDays(10);
        original.validTo = NOW_LDT.plusDays(80);
        when(coupons.selectById(8L)).thenReturn(original);
        org.mockito.ArgumentCaptor<CouponIssuer.Spec> spec =
                org.mockito.ArgumentCaptor.forClass(CouponIssuer.Spec.class);
        List<PromotionCalcApi.LineAllocation> part = List.of(
                new PromotionCalcApi.LineAllocation("11", PromoKind.COUPON, null, 8L, Money.usd("4.00"), null, null));

        // 部分退款：补发 4.00，批次按售后单号 + 原券，模板与原券天数沿用
        when(refunds.insertRefund(eq("C1"), anyString(), anyBool(), any())).thenReturn(1);
        when(usages.selectList(any())).thenReturn(List.of(usage(7, "COUPON", 8L, 1L, null, "COMPENSATION", "USED")));
        service.onRefund(new PromotionCalcApi.RefundNotice("P", "C1", false, part, "self.vsmall.2c"));
        verify(issuer).issue(spec.capture());
        assertThat(spec.getValue().faceValue()).isEqualByComparingTo("4.00");
        assertThat(spec.getValue().batchNo()).isEqualTo("REISSUE:C1:8");
        assertThat(spec.getValue().template()).isSameAs(comp);
        assertThat(spec.getValue().buyerId()).isEqualTo(42L);
        assertThat(spec.getValue().validDays()).isEqualTo(90);
        assertThat(spec.getValue().source()).isEqualTo(CouponSource.COMPENSATION);
        // 通知据此发退款场景专用模板（变更 iteration-4 #407）
        assertThat(spec.getValue().reason()).isEqualTo(com.yuanyuan.events.promotion.CouponIssued.REFUND_REISSUE);
        assertThat(spec.getValue().refNo()).isEqualTo("C1");
        verify(coupons, never()).returnAfterRefund(eq(8L), anyString(), any());

        // 已补发过同批次：不重复
        when(refunds.insertRefund(eq("C2"), anyString(), anyBool(), any())).thenReturn(1);
        when(coupons.selectCount(any())).thenReturn(1L);
        service.onRefund(new PromotionCalcApi.RefundNotice("P", "C2", false, part, "self.vsmall.2c"));
        verify(issuer, times(1)).issue(any());
        when(coupons.selectCount(any())).thenReturn(0L);

        // 整单退完、模板返还、此前没退过：返还原券，不补发
        when(refunds.insertRefund(eq("C3"), anyString(), anyBool(), any())).thenReturn(1);
        when(coupons.returnAfterRefund(eq(8L), anyString(), any())).thenReturn(1);
        service.onRefund(new PromotionCalcApi.RefundNotice("P", "C3", true, part, "self.vsmall.2c"));
        verify(coupons).returnAfterRefund(eq(8L), eq("P"), any());
        verify(issuer, times(1)).issue(any());

        // 整单退完、模板返还但原券已过期（返还 0 行）：补发
        when(refunds.insertRefund(eq("C3X"), anyString(), anyBool(), any())).thenReturn(1);
        when(coupons.returnAfterRefund(eq(8L), anyString(), any())).thenReturn(0);
        service.onRefund(new PromotionCalcApi.RefundNotice("P", "C3X", true, part, "self.vsmall.2c"));
        verify(issuer, times(2)).issue(any());

        // 整单退完但此前部分退款已补发：不返还原券，补发本次部分
        PromotionUsageRow refundedBefore = usage(7, "COUPON", 8L, 1L, null, "COMPENSATION", "USED");
        refundedBefore.refundedAmount = new BigDecimal("4.00");
        when(usages.selectList(any())).thenReturn(List.of(refundedBefore));
        when(refunds.insertRefund(eq("C4"), anyString(), anyBool(), any())).thenReturn(1);
        service.onRefund(new PromotionCalcApi.RefundNotice("P", "C4", true, part, "self.vsmall.2c"));
        verify(coupons, times(2)).returnAfterRefund(eq(8L), anyString(), any());
        verify(issuer, times(3)).issue(any());

        // 整单退完但模板不返还：补发
        comp.returnOnRefund = false;
        when(usages.selectList(any())).thenReturn(List.of(usage(7, "COUPON", 8L, 1L, null, "COMPENSATION", "USED")));
        when(refunds.insertRefund(eq("C5"), anyString(), anyBool(), any())).thenReturn(1);
        service.onRefund(new PromotionCalcApi.RefundNotice("P", "C5", true, part, "self.vsmall.2c"));
        verify(issuer, times(4)).issue(any());

        // 营销券部分退款不补发
        when(usages.selectList(any())).thenReturn(List.of(usage(9, "COUPON", 8L, 1L, null, "MARKETING", "USED")));
        comp.purpose = "MARKETING";
        when(refunds.insertRefund(eq("C6"), anyString(), anyBool(), any())).thenReturn(1);
        service.onRefund(new PromotionCalcApi.RefundNotice("P", "C6", false, part, "self.vsmall.2c"));
        verify(issuer, times(4)).issue(any());
    }

    private static boolean anyBool() {
        return org.mockito.ArgumentMatchers.anyBoolean();
    }
}
