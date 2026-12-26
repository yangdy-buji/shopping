package com.yuanyuan.spi.logistics;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.util.Objects;

/**
 * 一张运单的实际费用（契约 1.4，cn-#126）。
 *
 * @param carrierCode 平台标准承运商码
 * @param trackingNo 运单号
 * @param total 寄件方承担的费用合计（已减优惠，不含到付与代收款）
 * @param chargedWeightOz 计费重量（盎司），承运商没给时为空
 */
public record ShippingCost(String carrierCode, String trackingNo, Money total, BigDecimal chargedWeightOz) {

    public ShippingCost {
        Objects.requireNonNull(carrierCode, "carrierCode");
        Objects.requireNonNull(trackingNo, "trackingNo");
        Objects.requireNonNull(total, "total");
    }
}
