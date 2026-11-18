package com.yuanyuan.spi.supply;

/**
 * 货源契约的原因码（{@code SpiException.reasonCode()}）。业务拒绝用 {@link RejectReasonCode} 的名称；下面是请求非法（{@code INVALID_REQUEST}）
 * 的原因码。
 */
public final class SupplyReasons {

    /** webhook 验签失败、密钥未配置或报文不是该供应商的格式：平台返回 401 且不落库。 */
    public static final String WEBHOOK_SIGNATURE_INVALID = "WEBHOOK_SIGNATURE_INVALID";

    /** {@link AdapterState} 超过 4 KB。 */
    public static final String ADAPTER_STATE_TOO_LARGE = "ADAPTER_STATE_TOO_LARGE";

    /** {@link AdapterState} 不是 JSON 对象。 */
    public static final String ADAPTER_STATE_INVALID = "ADAPTER_STATE_INVALID";

    /** 标准模型缺必填字段或取值非法。 */
    public static final String MODEL_INVALID = "MODEL_INVALID";

    /** 能力声明与端口不一致（{@link SupplyProfileValidator}）。 */
    public static final String PROFILE_INCONSISTENT = "PROFILE_INCONSISTENT";

    /** 引用的供应商订单、变体或索赔不存在。 */
    public static final String NOT_FOUND = "NOT_FOUND";

    private SupplyReasons() {}
}
