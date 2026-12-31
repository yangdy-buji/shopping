package com.yuanyuan.web.buyer.trade;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.trade.api.CartAction;
import com.yuanyuan.trade.api.CheckoutAction;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.trade.api.CouponMode;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 买家交易接口的请求体与操作映射（专题“结算页与购物车组件化协议”§4.1、§6）。操作的 JSON 判别字段 type 与 CartAction / CheckoutAction 子类型的
 * {@code type()} 一致；这里用一个扁平的请求记录承载各子类型的字段，再按 type 映射为类型化操作（OpenAPI 生成的前端类型更直观；变更 #89）。
 * id、数量、金额一律以字符串收发。
 */
final class TradeRequests {

    private TradeRequests() {}

    /** 购物车或结算页的一个操作；未用到的字段为空。 */
    record ActionRequest(
            String type,
            List<String> lineKeys,
            String lineKey,
            String quantity,
            String sellerId,
            Boolean selected,
            String newOfferId,
            List<String> serviceOfferIds,
            Map<String, String> extAttrs,
            String path,
            String value,
            String addressId,
            String groupKey,
            String method,
            String couponId,
            String mode,
            String code,
            String promotionId,
            List<String> giftOfferIds,
            String serviceOfferId,
            String serviceLineKey,
            String slotId,
            String storeId,
            String contactName,
            String contactPhone) {}

    record ActionsRequest(Long expectVersion, Long requestSeq, List<ActionRequest> actions) {}

    record AddCartItemRequest(
            String offerId, String quantity, Map<String, String> extAttrs, List<String> serviceOfferIds) {
        AddCartItemRequest(String offerId, String quantity, Map<String, String> extAttrs) {
            this(offerId, quantity, extAttrs, null);
        }
    }

    record BuyNowLineRequest(String offerId, String quantity, List<String> serviceOfferIds) {
        BuyNowLineRequest(String offerId, String quantity) {
            this(offerId, quantity, null);
        }
    }

    /** @param source FROM_CART / BUY_NOW */
    /** @param reorderNo REORDER 来源的原子单号（再次购买直接结算，iteration-4 #335） */
    record CreateSessionRequest(
            String source,
            List<String> cartItemIds,
            List<BuyNowLineRequest> buyNowLines,
            String addressId,
            String reorderNo) {}

    record MoneyRequest(String amount, String currency) {}

    /**
     * @param savedMethodId 使用已保存的卡（id 字符串，切片 P A28）；与 confirmationRef 二选一
     * @param savePaymentMethod 保存本次的卡
     */
    record PaymentMethodRequest(
            String methodType, String confirmationRef, String savedMethodId, Boolean savePaymentMethod) {

        CheckoutApi.PaymentMethodConfirmation toConfirmation() {
            Long saved = null;
            if (savedMethodId != null && !savedMethodId.isBlank()) {
                try {
                    saved = Long.parseLong(savedMethodId.trim());
                } catch (NumberFormatException e) {
                    throw new BizException(
                            CommonError.COMMON_INVALID_ARGUMENT,
                            MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.invalidSavedMethodId"));
                }
            }
            return new CheckoutApi.PaymentMethodConfirmation(
                    methodType, saved == null ? confirmationRef : null, saved, Boolean.TRUE.equals(savePaymentMethod));
        }
    }

    record SubmitRequest(
            Long expectVersion,
            String submitToken,
            MoneyRequest expectedPayAmount,
            List<String> acceptedTermsVersions,
            String captchaToken,
            Boolean marketingSmsOptIn,
            PaymentMethodRequest paymentMethod,
            String groupSaleCode) {}

    record CancelRequest(String reason) {}

    record PayRequest(PaymentMethodRequest paymentMethod, String captchaToken) {}

    static long id(String s, String field) {
        try {
            return Long.parseLong(s);
        } catch (RuntimeException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.fieldInvalid", field));
        }
    }

    static Long optionalId(String s, String field) {
        return s == null || s.isBlank() ? null : id(s, field);
    }

    static Quantity quantity(String s) {
        try {
            return Quantity.of(s);
        } catch (RuntimeException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.quantityIsInvalid"));
        }
    }

    static Money money(MoneyRequest m) {
        if (m == null || m.amount() == null || m.amount().isBlank()) {
            return null;
        }
        if (m.currency() != null
                && !m.currency().isBlank()
                && !SiteContext.currencyCode().equals(m.currency())) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.currencyIsInvalid"));
        }
        try {
            return Money.of(new BigDecimal(m.amount().trim()), SiteContext.currency());
        } catch (NumberFormatException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.amountIsInvalid"));
        }
    }

    static List<Long> ids(List<String> list, String field) {
        return list == null ? List.of() : list.stream().map(s -> id(s, field)).toList();
    }

    private static List<String> keys(ActionRequest a) {
        if (a.lineKeys() != null) {
            return a.lineKeys();
        }
        return a.lineKey() == null ? List.of() : List.of(a.lineKey());
    }

    static CartAction cart(ActionRequest a) {
        String type = a.type() == null ? "" : a.type();
        return switch (type) {
            case "SELECT" -> new CartAction.Select(keys(a));
            case "UNSELECT" -> new CartAction.Unselect(keys(a));
            case "SELECT_SHOP" ->
                new CartAction.SelectShop(id(a.sellerId(), "sellerId"), !Boolean.FALSE.equals(a.selected()));
            case "SELECT_ALL" -> new CartAction.SelectAll(!Boolean.FALSE.equals(a.selected()));
            case "CHANGE_QTY" -> new CartAction.ChangeQty(a.lineKey(), quantity(a.quantity()));
            case "CHANGE_SKU" -> new CartAction.ChangeSku(a.lineKey(), id(a.newOfferId(), "newOfferId"));
            case "CHANGE_SERVICES" ->
                new CartAction.ChangeServices(a.lineKey(), ids(a.serviceOfferIds(), "serviceOfferIds"));
            case "CHANGE_LINE_ATTRS" ->
                new CartAction.ChangeLineAttrs(a.lineKey(), a.extAttrs() == null ? Map.of() : a.extAttrs());
            case "REMOVE" -> new CartAction.Remove(keys(a));
            case "CLEAR_INVALID" -> new CartAction.ClearInvalid();
            case "SET_FIELD" -> new CartAction.SetField(a.path(), a.value());
            default -> throw new BizException(com.yuanyuan.trade.api.TradeError.TRADE_CART_ACTION_UNSUPPORTED);
        };
    }

    static CouponMode couponMode(String mode) {
        try {
            return mode == null ? CouponMode.AUTO : CouponMode.valueOf(mode);
        } catch (IllegalArgumentException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.couponModeIsInvalid"));
        }
    }

    static CheckoutAction checkout(ActionRequest a) {
        String type = a.type() == null ? "" : a.type();
        return switch (type) {
            case "CHANGE_QTY" -> new CheckoutAction.ChangeQty(a.lineKey(), quantity(a.quantity()));
            case "CHANGE_SKU" -> new CheckoutAction.ChangeSku(a.lineKey(), id(a.newOfferId(), "newOfferId"));
            case "REMOVE_LINE" -> new CheckoutAction.RemoveLine(a.lineKey());
            case "CHANGE_LINE_ATTRS" ->
                new CheckoutAction.ChangeLineAttrs(a.lineKey(), a.extAttrs() == null ? Map.of() : a.extAttrs());
            case "SET_ADDRESS" -> new CheckoutAction.SetAddress(optionalId(a.addressId(), "addressId"), null);
            case "SET_SHIPPING" -> new CheckoutAction.SetShipping(a.groupKey(), a.method());
            case "SET_FULFILL_MODE" -> new CheckoutAction.SetFulfillMode(a.mode(), optionalId(a.storeId(), "storeId"));
            case "SET_PICKUP_CONTACT" -> new CheckoutAction.SetPickupContact(a.contactName(), a.contactPhone());
            case "APPLY_COUPON" -> new CheckoutAction.ApplyCoupon(id(a.couponId(), "couponId"));
            case "REMOVE_COUPON" -> new CheckoutAction.RemoveCoupon(id(a.couponId(), "couponId"));
            case "SET_COUPON_MODE" -> new CheckoutAction.SetCouponMode(couponMode(a.mode()));
            case "APPLY_PROMO_CODE" -> new CheckoutAction.ApplyPromoCode(a.code());
            case "REMOVE_PROMO_CODE" -> new CheckoutAction.RemovePromoCode(a.code());
            case "SELECT_GIFT" ->
                new CheckoutAction.SelectGift(
                        id(a.promotionId(), "promotionId"), ids(a.giftOfferIds(), "giftOfferIds"));
            case "TOGGLE_SERVICE" ->
                new CheckoutAction.ToggleService(
                        a.lineKey(), id(a.serviceOfferId(), "serviceOfferId"), !Boolean.FALSE.equals(a.selected()));
            case "HOLD_SLOT" -> new CheckoutAction.HoldSlot(a.serviceLineKey(), id(a.slotId(), "slotId"));
            case "SET_FIELD" -> new CheckoutAction.SetField(a.path(), a.value());
            default -> throw new BizException(com.yuanyuan.trade.api.TradeError.CHECKOUT_ACTION_UNSUPPORTED);
        };
    }
}
