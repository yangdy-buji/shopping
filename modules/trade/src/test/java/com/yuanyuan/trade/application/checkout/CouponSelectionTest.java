package com.yuanyuan.trade.application.checkout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.promotion.api.BuyerCouponApi;
import com.yuanyuan.promotion.api.CouponPurpose;
import com.yuanyuan.promotion.api.CouponSource;
import com.yuanyuan.promotion.api.CouponStatus;
import com.yuanyuan.promotion.api.CouponTab;
import com.yuanyuan.promotion.api.CouponType;
import com.yuanyuan.promotion.api.PromoKind;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import com.yuanyuan.promotion.api.UnusableReason;
import com.yuanyuan.trade.api.CheckoutAction;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.trade.api.CouponMode;
import com.yuanyuan.trade.application.pricing.PricingTestAccess;
import com.yuanyuan.trade.domain.CheckoutSession;
import com.yuanyuan.trade.domain.TradePricingInput;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 结算页选券：槽位判定、模式切换、券候选与不可用原因文案、选券模式 → 营销 Selection、详情页券提示。 */
class CouponSelectionTest {

    static final Instant NOW = Instant.parse("2026-12-10T00:00:00Z");

    static BuyerCouponApi.CouponView coupon(long id, CouponType type, CouponStatus status) {
        return new BuyerCouponApi.CouponView(
                id,
                9L,
                "C" + id,
                type,
                CouponPurpose.MARKETING,
                CouponSource.CLAIM,
                Money.usd("5"),
                null,
                null,
                Money.zero(),
                "Sitewide",
                NOW,
                NOW,
                status,
                null,
                "v1",
                false);
    }

    static CheckoutSession.Input input(CouponMode mode, Long item, Long ship) {
        return new CheckoutSession.Input(List.of(), 1L, Map.of(), mode, List.of(), Map.of(), Map.of(), item, ship);
    }

    static CheckoutApi.CheckoutResult last(List<CheckoutApi.CouponOptionView> options) {
        CheckoutApi.CheckoutResult r = mock(CheckoutApi.CheckoutResult.class);
        when(r.couponOptions()).thenReturn(options);
        return r;
    }

    final BuyerCouponApi coupons = mock(BuyerCouponApi.class);

    {
        when(coupons.myCoupons(eq(42L), eq(CouponTab.AVAILABLE), any()))
                .thenReturn(new PageResult<>(
                        List.of(
                                coupon(3L, CouponType.AMOUNT_OFF, CouponStatus.AVAILABLE),
                                coupon(4L, CouponType.SHIPPING_OFF, CouponStatus.AVAILABLE),
                                coupon(5L, CouponType.PERCENT_OFF, CouponStatus.LOCKED)),
                        3,
                        1,
                        200));
    }

    @Test
    void applyPutsCouponIntoSlotByTypeAndKeepsAutoChosenOther() {
        CheckoutActionHandlers.ApplyCoupon apply = new CheckoutActionHandlers.ApplyCoupon(coupons);
        assertThat(apply.actionType()).isEqualTo(CheckoutAction.ApplyCoupon.class);
        assertThat(apply.scope(new CheckoutAction.ApplyCoupon(3L))).isEqualTo(CheckoutActionHandler.RecalcScope.PRICE);
        CheckoutActionHandler.Context auto = new CheckoutActionHandler.Context(
                42L,
                last(List.of(
                        new CheckoutApi.CouponOptionView(3L, "C3", Money.usd("5"), true, true, null),
                        new CheckoutApi.CouponOptionView(4L, "C4", Money.usd("6"), false, true, null))));
        CheckoutSession.Input out = apply.apply(
                        input(CouponMode.AUTO, null, null), new CheckoutAction.ApplyCoupon(4L), auto)
                .input();
        assertThat(out.couponMode()).isEqualTo(CouponMode.MANUAL);
        assertThat(out.itemCouponId()).isEqualTo(3L);
        assertThat(out.shippingCouponId()).isEqualTo(4L);
        CheckoutSession.Input manual = apply.apply(
                        input(CouponMode.MANUAL, null, 4L),
                        new CheckoutAction.ApplyCoupon(3L),
                        new CheckoutActionHandler.Context(42L, null))
                .input();
        assertThat(manual.itemCouponId()).isEqualTo(3L);
        assertThat(manual.shippingCouponId()).isEqualTo(4L);
        assertThatThrownBy(() -> apply.apply(
                        input(CouponMode.AUTO, null, null),
                        new CheckoutAction.ApplyCoupon(5L),
                        new CheckoutActionHandler.Context(42L, null)))
                .isInstanceOf(CheckoutActionHandler.Invalid.class);
        CheckoutSession.Input none = apply.apply(
                        input(CouponMode.NONE, null, null), new CheckoutAction.ApplyCoupon(3L), auto)
                .input();
        assertThat(none.shippingCouponId()).isNull();
    }

    @Test
    void removeAndModeSwitch() {
        CheckoutActionHandlers.RemoveCoupon remove = new CheckoutActionHandlers.RemoveCoupon(coupons);
        assertThat(remove.actionType()).isEqualTo(CheckoutAction.RemoveCoupon.class);
        assertThat(remove.scope(new CheckoutAction.RemoveCoupon(3L)))
                .isEqualTo(CheckoutActionHandler.RecalcScope.PRICE);
        CheckoutActionHandler.Context ctx = new CheckoutActionHandler.Context(42L, null);
        CheckoutSession.Input a = remove.apply(
                        input(CouponMode.MANUAL, 3L, 4L), new CheckoutAction.RemoveCoupon(3L), ctx)
                .input();
        assertThat(a.itemCouponId()).isNull();
        assertThat(a.shippingCouponId()).isEqualTo(4L);
        CheckoutSession.Input b = remove.apply(
                        input(CouponMode.MANUAL, 3L, 4L), new CheckoutAction.RemoveCoupon(4L), ctx)
                .input();
        assertThat(b.shippingCouponId()).isNull();
        assertThatThrownBy(() ->
                        remove.apply(input(CouponMode.MANUAL, 3L, null), new CheckoutAction.RemoveCoupon(9L), ctx))
                .isInstanceOf(CheckoutActionHandler.Invalid.class);
        CheckoutActionHandler.Context auto = new CheckoutActionHandler.Context(
                42L, last(List.of(new CheckoutApi.CouponOptionView(3L, "C3", Money.usd("5"), true, true, null))));
        assertThat(remove.apply(input(CouponMode.AUTO, null, null), new CheckoutAction.RemoveCoupon(3L), auto)
                        .input()
                        .couponMode())
                .isEqualTo(CouponMode.MANUAL);

        CheckoutActionHandlers.SetCouponMode mode = new CheckoutActionHandlers.SetCouponMode();
        assertThat(mode.actionType()).isEqualTo(CheckoutAction.SetCouponMode.class);
        assertThat(mode.scope(new CheckoutAction.SetCouponMode(CouponMode.AUTO)))
                .isEqualTo(CheckoutActionHandler.RecalcScope.PRICE);
        CheckoutSession.Input n = mode.apply(
                        input(CouponMode.MANUAL, 3L, 4L), new CheckoutAction.SetCouponMode(CouponMode.NONE), ctx)
                .input();
        assertThat(n.couponMode()).isEqualTo(CouponMode.NONE);
        assertThat(n.itemCouponId()).isNull();
        assertThatThrownBy(() -> mode.apply(
                        input(CouponMode.AUTO, null, null), new CheckoutAction.SetCouponMode(CouponMode.MANUAL), ctx))
                .isInstanceOf(CheckoutActionHandler.Invalid.class);
        assertThatThrownBy(() ->
                        mode.apply(input(CouponMode.AUTO, null, null), new CheckoutAction.SetCouponMode(null), ctx))
                .isInstanceOf(CheckoutActionHandler.Invalid.class);
        // 旧会话（无槽位）与其他变换保留槽位
        CheckoutSession.Input old =
                new CheckoutSession.Input(List.of(), 1L, Map.of(), CouponMode.AUTO, List.of(), Map.of(), Map.of());
        assertThat(old.itemCouponId()).isNull();
        CheckoutSession.Input kept = input(CouponMode.MANUAL, 3L, 4L)
                .withAddress(2L)
                .withShippingMap(Map.of())
                .withAttrs(Map.of(), Map.of());
        assertThat(kept.itemCouponId()).isEqualTo(3L);
        assertThat(kept.shippingCouponId()).isEqualTo(4L);
    }

    @Test
    void optionsAndReasonTexts() {
        PromotionCalcApi.Selection chosen = new PromotionCalcApi.Selection(3L, 4L, false, Map.of());
        PromotionCalcApi.QuoteResult q = new PromotionCalcApi.QuoteResult(
                List.of(),
                List.of(),
                List.of(),
                List.of(
                        new PromotionCalcApi.CouponOption(
                                3L, 9L, "C3", CouponType.AMOUNT_OFF, true, Money.usd("5"), null, null, NOW),
                        new PromotionCalcApi.CouponOption(
                                null, 9L, "Code", CouponType.AMOUNT_OFF, true, Money.usd("5"), null, null, NOW),
                        new PromotionCalcApi.CouponOption(
                                6L,
                                9L,
                                "C6",
                                CouponType.AMOUNT_OFF,
                                false,
                                null,
                                UnusableReason.THRESHOLD_NOT_MET,
                                Money.usd("4.00"),
                                NOW)),
                List.of(new PromotionCalcApi.CouponOption(
                        4L, 8L, "C4", CouponType.SHIPPING_OFF, true, Money.usd("6"), null, null, NOW)),
                List.of(),
                List.of(),
                chosen,
                List.of(),
                null,
                Money.usd("11"),
                "q",
                "d");
        List<CheckoutApi.CouponOptionView> options = CheckoutViews.couponOptions(q);
        assertThat(options).extracting(CheckoutApi.CouponOptionView::couponId).containsExactly(3L, 6L, 4L);
        assertThat(options).filteredOn(CheckoutApi.CouponOptionView::selected).hasSize(2);
        assertThat(options.get(1).discount()).isEqualTo(Money.zero());
        assertThat(CheckoutViews.couponOptions(null)).isEmpty();
        for (UnusableReason r : UnusableReason.values()) {
            assertThat(CheckoutViews.unusableText(new PromotionCalcApi.CouponOption(
                            1L, 1L, "x", CouponType.AMOUNT_OFF, false, null, r, null, NOW)))
                    .isNotBlank();
        }
        assertThat(CheckoutViews.unusableText(new PromotionCalcApi.CouponOption(
                        1L,
                        1L,
                        "x",
                        CouponType.AMOUNT_OFF,
                        false,
                        null,
                        UnusableReason.THRESHOLD_NOT_MET,
                        Money.usd("4.00"),
                        NOW)))
                .isEqualTo("Spend $4.00 more to use this coupon.");
        // 中国站中文与人民币（cn-#76）
        for (UnusableReason r : UnusableReason.values()) {
            assertThat(CheckoutViews.unusableText(
                            new PromotionCalcApi.CouponOption(
                                    1L, 1L, "x", CouponType.AMOUNT_OFF, false, null, r, null, NOW),
                            true))
                    .matches("[\\u4e00-\\u9fff，]+");
        }
        assertThat(CheckoutViews.unusableText(
                        new PromotionCalcApi.CouponOption(
                                1L,
                                1L,
                                "x",
                                CouponType.AMOUNT_OFF,
                                false,
                                null,
                                UnusableReason.THRESHOLD_NOT_MET,
                                Money.usd("4.00"),
                                NOW),
                        true))
                .isEqualTo("再买 ¥4.00 可用");
        assertThat(CheckoutViews.unusableText(new PromotionCalcApi.CouponOption(
                        1L, 1L, "x", CouponType.AMOUNT_OFF, true, null, null, null, NOW)))
                .isNull();
    }

    @Test
    void selectionMappingAndDisplayHint() {
        assertThat(PricingTestAccess.selection(TradePricingInput.empty())).isNull();
        assertThat(PricingTestAccess.selection(null)).isNull();
        TradePricingInput none =
                new TradePricingInput(null, Map.of(), null, null, null, null, CouponMode.NONE, null, null);
        assertThat(PricingTestAccess.selection(none).noCoupon()).isTrue();
        TradePricingInput manual =
                new TradePricingInput(null, Map.of(), null, null, null, null, CouponMode.MANUAL, 3L, null);
        PromotionCalcApi.Selection s = PricingTestAccess.selection(manual);
        assertThat(s.couponId()).isEqualTo(3L);
        assertThat(s.shippingCouponId()).isZero();

        PromotionCalcApi.QuoteResult claimed = new PromotionCalcApi.QuoteResult(
                List.of(
                        new PromotionCalcApi.AppliedPromo(
                                PromoKind.ORDER_PROMO, "PROMOTION", 5L, "Save", Money.usd("5"), null),
                        new PromotionCalcApi.AppliedPromo(PromoKind.COUPON, "COUPON", 3L, "C3", Money.usd("4"), null)),
                List.of(),
                List.of(),
                List.of(new PromotionCalcApi.CouponOption(
                        3L, 9L, "C3", CouponType.AMOUNT_OFF, true, Money.usd("4"), null, null, NOW)),
                List.of(),
                List.of(),
                List.of(),
                null,
                List.of(),
                null,
                Money.usd("9"),
                "q",
                "d");
        assertThat(PricingTestAccess.hint(claimed).templateId()).isEqualTo(9L);
        assertThat(PricingTestAccess.hint(claimed).claimed()).isTrue();
        PromotionCalcApi.QuoteResult template = new PromotionCalcApi.QuoteResult(
                List.of(new PromotionCalcApi.AppliedPromo(
                        PromoKind.COUPON, "COUPON_TEMPLATE", 9L, "T", Money.usd("4"), null)),
                List.of(),
                List.of(),
                null,
                List.of(),
                List.of(),
                List.of(),
                null,
                List.of(),
                null,
                Money.usd("4"),
                "q",
                "d");
        assertThat(PricingTestAccess.hint(template).claimed()).isFalse();
        assertThat(PricingTestAccess.hint(null)).isNull();
        PromotionCalcApi.QuoteResult code = new PromotionCalcApi.QuoteResult(
                List.of(new PromotionCalcApi.AppliedPromo(
                        PromoKind.COUPON, "PROMO_CODE", 7L, "Code", Money.usd("4"), null)),
                List.of(),
                List.of(),
                null,
                List.of(),
                List.of(),
                List.of(),
                null,
                List.of(),
                null,
                Money.usd("4"),
                "q",
                "d");
        assertThat(PricingTestAccess.hint(code)).isNull();
        PromotionCalcApi.QuoteResult noOptions = new PromotionCalcApi.QuoteResult(
                List.of(new PromotionCalcApi.AppliedPromo(PromoKind.COUPON, "COUPON", 3L, "C3", Money.usd("4"), null)),
                List.of(),
                List.of(),
                null,
                List.of(),
                List.of(),
                List.of(),
                null,
                List.of(),
                null,
                Money.usd("4"),
                "q",
                "d");
        assertThat(PricingTestAccess.hint(noOptions).templateId()).isNull();
    }
}
