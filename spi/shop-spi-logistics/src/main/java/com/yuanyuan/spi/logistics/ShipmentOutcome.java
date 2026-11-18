package com.yuanyuan.spi.logistics;

/** 购买面单的结果：买到，或被拒（业务结果，不计入熔断）。 */
public sealed interface ShipmentOutcome permits ShipmentOutcome.Purchased, ShipmentOutcome.Rejected {

    record Purchased(PurchasedLabel label) implements ShipmentOutcome {}

    /**
     * @param reason {@link ShippingReasons} 里的原因码
     * @param providerCode 供应商自己的错误码（排查用），没有为空
     */
    record Rejected(String reason, String providerCode) implements ShipmentOutcome {}
}
