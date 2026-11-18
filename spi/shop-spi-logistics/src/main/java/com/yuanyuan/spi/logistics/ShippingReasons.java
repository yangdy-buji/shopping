package com.yuanyuan.spi.logistics;

/** 物流契约的标准原因码（{@link ShipmentOutcome.Rejected#reason()} 与 {@code SpiException#reasonCode()}）。 */
public final class ShippingReasons {

    /** 供应商账户余额不足（面单被拒）。 */
    public static final String INSUFFICIENT_BALANCE = "INSUFFICIENT_BALANCE";

    /** 收发件地址无效（面单被拒）。 */
    public static final String ADDRESS_INVALID = "ADDRESS_INVALID";

    /** 承运商拒收（面单被拒，地址以外的原因）。 */
    public static final String CARRIER_REJECTED = "CARRIER_REJECTED";

    /** 没有可用的服务报价（面单被拒）。 */
    public static final String NO_RATE = "NO_RATE";

    /** webhook 验签失败、未配置密钥或请求体不是合法事件（{@code INVALID_REQUEST}）。 */
    public static final String WEBHOOK_SIGNATURE_INVALID = "WEBHOOK_SIGNATURE_INVALID";

    private ShippingReasons() {}
}
