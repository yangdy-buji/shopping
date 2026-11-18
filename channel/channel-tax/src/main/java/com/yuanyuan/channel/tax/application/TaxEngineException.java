package com.yuanyuan.channel.tax.application;

/**
 * 税务引擎调用失败（平台 SPI 计划 M4）：把运行时与接入包的 {@code SpiException} 归成 {@link TaxProviderService} 分支要的三类，语义与迁移前
 * {@code StripeApiException} 的 {@code unavailable()} / {@code outage()} / {@code addressInvalid()} 逐项对应。消息只含分类与原因码，不含请求内容。
 */
public class TaxEngineException extends RuntimeException {

    /** 失败的类别。 */
    public enum Kind {
        /** 引擎不可用（网络、超时、限流、5xx、鉴权失败、熔断打开、包不可用、响应不一致）：计价降级，提交与冲回交给事件发布登记重试。 */
        UNAVAILABLE,
        /** 收货地址无法定位税区：报地址无效，不降级。 */
        ADDRESS_INVALID,
        /** 请求被拒（参数问题、计算过期、行不符）：计价降级并告警，提交报计算过期，冲回报不符。 */
        REJECTED
    }

    /** 熔断打开（运行时在发出请求前拒绝）的原因。 */
    public static final String CIRCUIT_OPEN = "circuit_open";

    /** 引擎响应不一致的原因（不是渠道故障）。 */
    public static final String INCONSISTENT = "inconsistent_response";

    private final Kind kind;
    private final boolean outage;
    private final String reason;

    /**
     * @param outage 渠道故障（触发计价冷却）：不可用里去掉「响应不一致」——请求是通的，停调也救不了（iteration-5 #450、#751）
     * @param reason 原因（SpiException 分类小写、原因码或 {@link #CIRCUIT_OPEN}）
     */
    public TaxEngineException(Kind kind, boolean outage, String reason, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
        this.outage = outage;
        this.reason = reason;
    }

    public Kind kind() {
        return kind;
    }

    public boolean unavailable() {
        return kind == Kind.UNAVAILABLE;
    }

    public boolean outage() {
        return outage;
    }

    public boolean addressInvalid() {
        return kind == Kind.ADDRESS_INVALID;
    }

    public String reason() {
        return reason;
    }
}
