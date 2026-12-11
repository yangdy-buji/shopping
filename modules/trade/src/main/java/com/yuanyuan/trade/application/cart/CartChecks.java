package com.yuanyuan.trade.application.cart;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.trade.api.CartApi.CartOwner;
import com.yuanyuan.trade.api.TradeError;
import java.util.ArrayList;
import java.util.List;

/** 购物车入参与行查找的校验，各购物车类共用。 */
final class CartChecks {

    private CartChecks() {}

    static int maxLines(CartOwner owner) {
        return owner.userId() != null ? CartService.USER_MAX_LINES : CartService.GUEST_MAX_LINES;
    }

    static void validate(CartOwner owner) {
        if (owner == null
                || (owner.userId() == null
                        && (owner.guestCartToken() == null
                                || owner.guestCartToken().isBlank()))) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "trade.cartOwnerRequired"));
        }
    }

    static void requireQuantity(Quantity q) {
        if (q == null || !q.isPositive() || !q.isWhole()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "trade.quantity"));
        }
    }

    static CartModel.Line line(CartModel m, String lineKey) {
        return m.line(lineKey).orElseThrow(() -> new BizException(TradeError.TRADE_CART_LINE_NOT_FOUND));
    }

    static List<CartModel.Line> keys(CartModel m, List<String> lineKeys) {
        List<CartModel.Line> out = new ArrayList<>();
        for (String k : lineKeys == null ? List.<String>of() : lineKeys) {
            out.add(line(m, k));
        }
        return out;
    }
}
