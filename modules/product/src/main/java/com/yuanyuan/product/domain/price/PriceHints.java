package com.yuanyuan.product.domain.price;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.DefaultMessages;
import com.yuanyuan.common.model.CardMinimum;
import com.yuanyuan.product.api.PriceHint;
import com.yuanyuan.product.api.PriceType;
import java.util.List;

/**
 * 设价提示（变更 iteration-5 #782）：只针对买家支付的价格（REGULAR、SALE）。低于银行卡最低扣款 $0.50（{@link CardMinimum}）时提示
 * “单独购买无法用卡支付”，价格照常保存，不进护栏（不二次确认、不审批）。纯计算，改价结果每次按金额重算（不落库）。
 */
public final class PriceHints {

    private PriceHints() {}

    public static List<PriceHint> of(PriceType type, Money amount) {
        if ((type == PriceType.REGULAR || type == PriceType.SALE) && CardMinimum.below(amount)) {
            return List.of(hint(PriceHint.BELOW_CARD_MINIMUM));
        }
        return List.of();
    }

    static PriceHint hint(String code) {
        String key = PriceHint.KEY_PREFIX + code;
        return new PriceHint(code, DefaultMessages.find(key, List.of()).orElse(code), key);
    }
}
