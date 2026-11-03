package com.yuanyuan.pricing.core;

import com.yuanyuan.common.Money;

/** 退款拆分结果的一项：某组件本次退的金额（带符号，与 order_amount_detail 同号）；purpose 透传自 {@link ComponentBalance#purpose()}。 */
public record ComponentAmount(AmountComponent component, String sourceId, String bearer, Money amount, String purpose) {

    /** 无券用途的构造器（purpose = null），保持源码兼容（变更 iteration-4 #360）。 */
    public ComponentAmount(AmountComponent component, String sourceId, String bearer, Money amount) {
        this(component, sourceId, bearer, amount, null);
    }
}
