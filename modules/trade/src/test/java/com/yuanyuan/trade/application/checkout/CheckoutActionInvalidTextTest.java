package com.yuanyuan.trade.application.checkout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Quantity;
import com.yuanyuan.trade.api.CheckoutAction;
import com.yuanyuan.trade.api.CouponMode;
import com.yuanyuan.trade.application.FieldWhitelist;
import com.yuanyuan.trade.domain.CheckoutSession;
import com.yuanyuan.user.api.BuyerApi;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/**
 * 结算页操作校验失败带文案 key（提示文案 I18N 第二阶段 · 交易，iteration-4 #290）：{@code Invalid.getMessage()} 是与迁移前逐字一致的英文，
 * {@code text()} 是 CHECKOUT_ACTION_INVALID 的变体 key。
 */
class CheckoutActionInvalidTextTest {

    static final CheckoutActionHandler.Context CTX = new CheckoutActionHandler.Context(1L, null);

    static CheckoutSession.Input input(String... lineKeys) {
        List<CheckoutSession.LineInput> lines = java.util.Arrays.stream(lineKeys)
                .map(k -> new CheckoutSession.LineInput(k, 1L, null, Quantity.ONE, List.of(), Map.of(), null))
                .toList();
        return new CheckoutSession.Input(lines, 1L, Map.of(), CouponMode.AUTO, List.of(), Map.of(), Map.of());
    }

    static void invalid(ThrowingCallable call, String variant, String english) {
        assertThatThrownBy(call).isInstanceOfSatisfying(CheckoutActionHandler.Invalid.class, e -> {
            assertThat(e.text().key()).isEqualTo("CHECKOUT_ACTION_INVALID." + variant);
            assertThat(e.getMessage()).isEqualTo(english);
        });
    }

    @Test
    void handlersRejectWithKeysAndUnchangedEnglish() {
        var qty = new CheckoutActionHandlers.ChangeQty();
        invalid(
                () -> qty.apply(input("L1"), new CheckoutAction.ChangeQty("L1", Quantity.ZERO), CTX),
                "quantity",
                "Quantity must be a whole number greater than 0.");
        invalid(
                () -> qty.apply(input("L1"), new CheckoutAction.ChangeQty("L9", Quantity.ONE), CTX),
                "lineGone",
                "This item is no longer in your order.");
        invalid(
                () -> new CheckoutActionHandlers.RemoveLine()
                        .apply(input("L1"), new CheckoutAction.RemoveLine("L1"), CTX),
                "lastLine",
                "At least one item is required.");
        invalid(
                () -> new CheckoutActionHandlers.ChangeLineAttrs(
                                mock(com.yuanyuan.product.api.OfferInternalApi.class),
                                mock(com.yuanyuan.config.api.ExtDefinitionQueryApi.class))
                        .apply(input("L1"), new CheckoutAction.ChangeLineAttrs("L1", Map.of("a", "b")), CTX),
                "lineGone",
                "This item is no longer in your order.");
        var address = new CheckoutActionHandlers.SetAddress(mock(BuyerApi.class));
        invalid(
                () -> address.apply(input("L1"), new CheckoutAction.SetAddress(null, null), CTX),
                "addressRequired",
                "Please choose an address.");
        invalid(
                () -> new CheckoutActionHandlers.SetShipping()
                        .apply(input("L1"), new CheckoutAction.SetShipping("G1", "TELEPORT"), CTX),
                "shippingMethodUnavailable",
                "This shipping method isn't available.");
        invalid(
                () -> new CheckoutActionHandlers.SetCouponMode()
                        .apply(input("L1"), new CheckoutAction.SetCouponMode(CouponMode.MANUAL), CTX),
                "couponMode",
                "Choose automatic coupons or no coupon.");
        invalid(
                () -> new CheckoutActionHandlers.ApplyPromoCode()
                        .apply(input("L1"), new CheckoutAction.ApplyPromoCode("bad code!"), CTX),
                "promoCodeFormat",
                "Enter a valid promo code.");
        FieldWhitelist whitelist = mock(FieldWhitelist.class);
        var field = new CheckoutActionHandlers.SetField(whitelist);
        invalid(
                () -> field.apply(input("L1"), new CheckoutAction.SetField("cartAttrs.x", "v"), CTX),
                "fieldNotChangeable",
                "This field can't be changed.");
        // 白名单原因沿用 COMMON_INVALID_ARGUMENT.trade.* key
        when(whitelist.validate(any(), any()))
                .thenReturn(Optional.of(com.yuanyuan.common.i18n.MessageText.variant(
                        com.yuanyuan.common.CommonError.COMMON_INVALID_ARGUMENT, "trade.fieldTooLong")));
        assertThatThrownBy(() -> field.apply(input("L1"), new CheckoutAction.SetField("orderAttrs.x", "v"), CTX))
                .isInstanceOfSatisfying(CheckoutActionHandler.Invalid.class, e -> {
                    assertThat(e.text().key()).isEqualTo("COMMON_INVALID_ARGUMENT.trade.fieldTooLong");
                    assertThat(e.getMessage()).isEqualTo("This field is too long.");
                });
    }
}
