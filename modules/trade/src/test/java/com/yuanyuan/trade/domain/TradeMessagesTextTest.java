package com.yuanyuan.trade.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.DefaultMessages;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.trade.api.ActionView;
import com.yuanyuan.trade.api.CartApi.CartAdjustment;
import com.yuanyuan.trade.api.CheckoutApi.PriceChange;
import com.yuanyuan.trade.api.CheckoutApi.PromoCodeView;
import com.yuanyuan.trade.api.OrderActionCodes;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.infrastructure.TradeJson;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 提示文案 I18N 第二阶段 · 交易（iteration-4 #290–#299）：trade 的 BizException 字面量、包装工具、结算变化提示、购物车调整提示、
 * 可执行操作原因改为资源 key 后，用生产的 {@link DefaultMessages}（MessageFormat）渲染每个新 key，与迁移前的 Java 字面量 / 拼接 / formatted
 * 结果逐条比对一致（参数取含撇号、花括号与 null 的样例）。
 */
class TradeMessagesTextTest {

    /** 迁移前的英文（Java 字面量原文或原拼接表达式）→ 迁移后的 key 与参数。 */
    private static Map<MessageText, String> cases() {
        Map<MessageText, String> m = new LinkedHashMap<>();
        // 订单可执行操作（DefaultOrderActionPolicy）、改地址、运营操作
        put(m, na("notAvailable"), "This action isn't available for this order.");
        put(m, na("payWindowClosed"), "The payment window for this order has closed.");
        put(m, na("trackingUnavailable"), "Tracking isn't available yet.");
        put(m, na("completeShippedOnly"), "Only shipped orders can be completed.");
        put(m, na("completionHeld"), "Completion is on hold (after-sales, logistics exception or dispute).");
        put(m, na("postponeShippedOnly"), "Only shipped orders can be postponed.");
        put(m, na("cannotCancel"), "This order can no longer be canceled.");
        put(m, na("disputeHold"), "This order is under a payment dispute.");
        put(m, na("shippedReturnAfterDelivery"), "This order has shipped. You can request a return after delivery.");
        put(m, na("requestInProgress"), "A cancellation or return is already in progress.");
        put(m, na("addressNotChangeable"), "The shipping address can't be changed for this order.");
        put(
                m,
                na("packageShipped"),
                "Your package has shipped. Contact the carrier to redirect it, or contact customer service.");
        put(m, na("orderLocked"), "This order can no longer be changed.");
        put(m, na("reasonRequired"), "A reason is required.");
        put(m, na("requestIdUsed"), "The request id was already used.");
        put(m, na("completionOnHold"), "Completion is on hold or the order changed.");
        put(m, na("postponeRange"), "Postpone by 1 to 30 days.");
        for (int max : new int[] {0, 1, 2, 3, 12, 1000}) {
            String times = switch (max) {
                case 1 -> "once";
                case 2 -> "twice";
                default -> "%d times".formatted(max);
            };
            put(
                    m,
                    DefaultOrderActionPolicy.addressLimitReason(max),
                    "The shipping address can only be changed %s per order.".formatted(times));
        }
        // 退款账本不变量（含 null 参数：原 %s / %d 渲染为 "null"）
        put(
                m,
                MessageText.variant(
                        TradeError.TRADE_STATUS_INVALID,
                        "refundExceedsComponent",
                        "S1'{x}",
                        String.valueOf(12345678L),
                        "ITEM_PRICE"),
                "refund exceeds component balance: order=%s, item=%d, component=%s"
                        .formatted("S1'{x}", 12345678L, "ITEM_PRICE"));
        Long nullItem = null;
        String nullComponent = null;
        put(
                m,
                MessageText.variant(
                        TradeError.TRADE_STATUS_INVALID,
                        "refundExceedsComponent",
                        "S2",
                        String.valueOf(nullItem),
                        String.valueOf(nullComponent)),
                "refund exceeds component balance: order=%s, item=%d, component=%s"
                        .formatted("S2", nullItem, nullComponent));
        put(
                m,
                MessageText.variant(TradeError.TRADE_STATUS_INVALID, "refundExceedsPayAmount", "P'9"),
                "refund exceeds order pay amount: order=%s".formatted("P'9"));
        // 购物车
        put(
                m,
                MessageText.variant(TradeError.TRADE_CART_ACTION_UNSUPPORTED, "addOnServices"),
                "Add-on services aren't available yet.");
        put(
                m,
                MessageText.variant(TradeError.TRADE_CART_NOT_ALLOWED, "unavailable"),
                "This item is no longer available.");
        put(m, MessageText.of(TradeError.TRADE_CART_NOT_ALLOWED), "This item can't be added to the cart.");
        put(
                m,
                MessageText.variant(TradeError.TRADE_CART_NOT_ALLOWED, "giftOnly"),
                "This item is only available as a gift.");
        put(m, MessageText.variant(TradeError.TRADE_CART_NOT_ALLOWED, "preOrder"), "Pre-orders aren't supported yet.");
        put(m, MessageText.variant(TradeError.TRADE_CART_NOT_ALLOWED, "outOfStock"), "This item is out of stock.");
        put(m, common("sameItemOption"), "Choose another option of the same item.");
        put(m, common("cartOwnerRequired"), "A cart owner is required.");
        put(m, common("quantity"), "Quantity must be a whole number greater than 0.");
        put(
                m,
                MessageText.variant(CommonError.COMMON_CONFLICT, "trade.cartUpdatedElsewhere"),
                "Your cart was updated elsewhere. Please try again.");
        put(m, common("fieldPathRequired"), "Field path is required.");
        put(m, common("fieldTooLong"), "This field is too long.");
        put(m, common("fieldBoolean"), "This field must be true or false.");
        put(m, common("fieldValueNotAllowed"), "This value isn't allowed.");
        put(m, common("fieldNotChangeable"), "This field can't be changed.");
        put(m, MessageText.of("cart.adjustment.ATTR_DROPPED"), "Item options aren't available yet and were removed.");
        put(m, MessageText.of("cart.adjustment.MERGED"), "Quantity updated in your cart.");
        put(
                m,
                MessageText.of("cart.adjustment.MERGED.option"),
                "This option is already in your cart; quantities were combined.");
        put(m, MessageText.of("cart.adjustment.MERGED.guest"), "Items from your guest cart were combined.");
        put(m, MessageText.of("cart.adjustment.LINES_OVER_LIMIT"), "Your cart is full; some items weren't added.");
        for (Quantity q : List.of(Quantity.of(1), Quantity.of(1500), new Quantity(new BigDecimal("3.0")))) {
            put(
                    m,
                    MessageText.of("cart.adjustment.QTY_CAPPED_STOCK", String.valueOf(q)),
                    "Only %s available. We've updated the quantity.".formatted(q));
            put(
                    m,
                    MessageText.of("cart.adjustment.QTY_CAPPED_LIMIT", String.valueOf(q)),
                    "Limit %s for this item. We've updated the quantity.".formatted(q));
            put(
                    m,
                    MessageText.of("price.change.QTY_CAPPED", String.valueOf(q)),
                    "We've updated the quantity to %s, the most you can buy.".formatted(q));
        }
        // 结算会话与操作
        put(m, common("checkoutItemsRequired"), "Select items to check out.");
        put(m, common("buyNowItemRequired"), "Choose an item to buy.");
        put(m, common("checkoutSourceRequired"), "Checkout source is required.");
        put(
                m,
                MessageText.variant(TradeError.CHECKOUT_ACTION_UNSUPPORTED, "addOnServices"),
                "Add-on services aren't available yet.");
        put(
                m,
                MessageText.variant(TradeError.CHECKOUT_ACTION_UNSUPPORTED, "reorder"),
                "Reorder from checkout isn't available yet.");
        put(m, invalid("noChanges"), "No changes to apply.");
        put(m, invalid("lineGone"), "This item is no longer in your order.");
        put(m, invalid("quantity"), "Quantity must be a whole number greater than 0.");
        put(m, invalid("sameItemOption"), "Choose another option of the same item.");
        put(m, invalid("optionUnavailable"), "This option isn't available.");
        put(m, invalid("lastLine"), "At least one item is required.");
        put(m, invalid("lineAttrsUnavailable"), "Item options aren't available yet.");
        put(m, invalid("savedAddressOnly"), "Please choose a saved address.");
        put(m, invalid("addressRequired"), "Please choose an address.");
        put(m, invalid("addressUnavailable"), "This address isn't available.");
        put(m, invalid("shippingMethodUnavailable"), "This shipping method isn't available.");
        put(m, invalid("shipmentGone"), "This shipment is no longer in your order.");
        put(
                m,
                invalid("shippingMethodUnavailableForShipment"),
                "This shipping method isn't available for this shipment.");
        put(m, invalid("couponUnavailable"), "This coupon isn't available.");
        put(m, invalid("couponNotApplied"), "This coupon isn't applied to your order.");
        put(m, invalid("couponMode"), "Choose automatic coupons or no coupon.");
        put(m, invalid("promoCodeFormat"), "Enter a valid promo code.");
        put(m, invalid("fieldNotChangeable"), "This field can't be changed.");
        // 结算变化提示
        put(m, MessageText.of("price.change.GROUP_CHANGED"), "Your items have been regrouped for shipping.");
        for (String delta : List.of("1.50", "0.01", "1234.00")) {
            put(m, MessageText.of("price.change.FREIGHT_CHANGED.increase", delta), "Shipping " + ("+$" + delta));
            put(m, MessageText.of("price.change.FREIGHT_CHANGED.decrease", delta), "Shipping " + ("-$" + delta));
        }
        put(m, MessageText.of("price.change.PRICE_CHANGED"), "The price of this item has changed.");
        put(m, MessageText.of("price.change.TAX_CHANGED"), "Sales tax updated.");
        put(
                m,
                MessageText.of("price.change.MERGED"),
                "This option was already in your order; quantities were combined.");
        // 限购规则
        put(m, limit("notFound"), "Purchase limit rule not found.");
        put(m, limit("concurrentChange"), "The rule was changed by someone else.");
        put(m, limit("scopeRequired"), "Scope is required.");
        put(m, limit("limitRequired"), "Set a per-order or per-customer limit.");
        put(m, limit("wholeNumber"), "Limits must be whole numbers greater than 0.");
        put(m, limit("windowRequired"), "A per-customer limit needs a time window.");
        put(m, limit("activityTimeRequired"), "An activity limit needs a start and end time.");
        put(m, limit("timeRange"), "End time must be after start time.");
        // 优惠码（交易转述）
        put(m, MessageText.of("promo.code.NOT_VALIDATED"), "This code isn't valid.");
        return m;
    }

    @Test
    void everyNewKeyRendersExactlyTheOriginalEnglish() {
        List<String> problems = new ArrayList<>();
        cases().forEach((text, original) -> {
            String rendered = DefaultMessages.find(text).orElse("<missing " + text.key() + ">");
            if (!rendered.equals(original)) {
                problems.add("%s%s: [%s] != [%s]".formatted(text.key(), text.args(), rendered, original));
            }
        });
        assertThat(problems).isEmpty();
        assertThat(cases()).hasSizeGreaterThan(90);
    }

    @Test
    void actionPolicyShowsAndThrowsTheSameKey() {
        DefaultOrderActionPolicy policy = new DefaultOrderActionPolicy(() -> 1);
        Iteration3DomainTest.OrderActionPolicyFacts f =
                Iteration3DomainTest.facts(com.yuanyuan.trade.api.OrderStatus.WAIT_SHIP);
        f.type = FulfillmentType.PHYSICAL;
        f.changes = 1;
        var ctx = DefaultOrderActionPolicy.context(f.build());
        ActionView v = policy.evaluate(
                OrderActionCodes.MODIFY_ADDRESS, ctx, com.yuanyuan.trade.api.Viewer.BUYER, java.time.Instant.EPOCH);
        assertThat(v.enabled()).isFalse();
        assertThat(v.reason()).isEqualTo("The shipping address can only be changed once per order.");
        assertThat(v.reasonKey()).isEqualTo("TRADE_ADDRESS_CHANGE_LIMIT.once");
        assertThatThrownBy(() -> policy.check(
                        OrderActionCodes.MODIFY_ADDRESS,
                        ctx,
                        com.yuanyuan.trade.api.Viewer.BUYER,
                        java.time.Instant.EPOCH))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.code()).isEqualTo("TRADE_ACTION_NOT_ALLOWED");
                    assertThat(e.messageKey()).isEqualTo("TRADE_ADDRESS_CHANGE_LIMIT.once");
                    assertThat(e.getMessage()).isEqualTo(v.reason());
                });
        // 旧式固定文案（无 key）的 ActionView 仍可构造，reasonText 为空
        assertThat(new ActionView("X", false, "Legacy.", null).reasonText()).isNull();
    }

    @Test
    void recordsCarryKeyAndEnglishAndOldRedisJsonStillReads() {
        PriceChange c = PriceChange.keyed(
                "FREIGHT_CHANGED",
                null,
                MessageText.of("price.change.FREIGHT_CHANGED.increase", "2.00"),
                Money.usd(new BigDecimal("2.00")));
        assertThat(c.message()).isEqualTo("Shipping +$2.00");
        assertThat(c.messageKey()).isEqualTo("price.change.FREIGHT_CHANGED.increase");
        assertThat(c.args()).containsExactly("2.00");
        PriceChange round = TradeJson.read(TradeJson.write(c), PriceChange.class);
        assertThat(round).isEqualTo(c);
        // 迁移前写入 Redis 的结算结果：只有 code / lineKey / message / amountDelta
        PriceChange old = TradeJson.read(
                "{\"code\":\"TAX_CHANGED\",\"lineKey\":null,\"message\":\"Sales tax updated.\",\"amountDelta\":null}",
                PriceChange.class);
        assertThat(old.messageKey()).isNull();
        assertThat(old.args()).isEmpty();
        assertThat(old.message()).isEqualTo("Sales tax updated.");

        CartAdjustment a =
                CartAdjustment.keyed("L1", "QTY_CAPPED_STOCK", MessageText.of("cart.adjustment.QTY_CAPPED_STOCK", "2"));
        assertThat(a.message()).isEqualTo("Only 2 available. We've updated the quantity.");
        assertThat(a.withLineKey("9").messageKey()).isEqualTo("cart.adjustment.QTY_CAPPED_STOCK");
        PromoCodeView p = PromoCodeView.keyed("SAVE", true, MessageText.of("promo.code.APPLIED", "Spring {Sale}'s"));
        assertThat(p.message()).isEqualTo("Code applied: " + "Spring {Sale}'s");
        PromoCodeView oldPromo = TradeJson.read(
                "{\"code\":\"X\",\"valid\":false,\"message\":\"This code isn't valid.\"}", PromoCodeView.class);
        assertThat(oldPromo.messageKey()).isNull();
    }

    @Test
    void submitBlockedDetailsCarryTheWarningKey() {
        var w = PriceWarnings.variant(PriceWarnings.LIMIT_EXCEEDED, "L1", PriceWarnings.V_PER_ORDER, 2, 1);
        Map<String, Object> d = PriceWarnings.blockedDetails(w);
        assertThat(d)
                .containsEntry("code", "LIMIT_EXCEEDED")
                .containsEntry("lineKey", "L1")
                .containsEntry("reason", "Limit 2 per order. You can buy 1 more.")
                .containsEntry("reasonKey", "price.warning.LIMIT_EXCEEDED.perOrder")
                .containsEntry("reasonArgs", List.of("2", "1"));
        // 转述其他模块自由文案的警告没有 key：只有原来的三个字段
        Map<String, Object> literal =
                PriceWarnings.blockedDetails(PriceWarnings.literal(PriceWarnings.UNDELIVERABLE, null, "Carrier text."));
        assertThat(literal).containsOnlyKeys("code", "lineKey", "reason").containsEntry("lineKey", "");
    }

    private static void put(Map<MessageText, String> m, MessageText text, String original) {
        m.put(text, original);
    }

    private static MessageText na(String variant) {
        return MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, variant);
    }

    private static MessageText common(String variant) {
        return MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "trade." + variant);
    }

    private static MessageText invalid(String variant) {
        return MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, variant);
    }

    private static MessageText limit(String variant) {
        return MessageText.variant(TradeError.TRADE_LIMIT_RULE_INVALID, variant);
    }
}
