package com.yuanyuan.spi.tax;

/** 税务契约的标准原因码（{@code SpiException#reasonCode()}）。 */
public final class TaxReasons {

    /** 收货地址无法定位税区（{@code BUSINESS_REJECTED}）：平台报地址无效，不降级。 */
    public static final String ADDRESS_INVALID = "ADDRESS_INVALID";

    /** 引擎返回的行与请求对不上、或合计对不上（{@code INVALID_REQUEST}）：请求是通的，不计入熔断；平台按备用税率估算。 */
    public static final String INCONSISTENT_RESPONSE = "inconsistent_response";

    /** 计算已过期或交易不存在（{@code INVALID_REQUEST}）。 */
    public static final String NOT_FOUND = "NOT_FOUND";

    private TaxReasons() {}
}
