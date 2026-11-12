package com.yuanyuan.channel.tax.infrastructure;

/**
 * Stripe 调用失败。status = 0 表示网络错误或超时（未收到响应）；可重试的失败（网络、429、5xx）在重试用尽后才抛出。
 * 消息只含 Stripe 的错误类型与代码，不含请求内容（地址属于个人信息）。
 */
public class StripeApiException extends RuntimeException {

    private final int status;
    private final String type;
    private final String code;

    public StripeApiException(int status, String type, String code, String message, Throwable cause) {
        super("stripe " + status + " " + type + "/" + code + ": " + message, cause);
        this.status = status;
        this.type = type;
        this.code = code;
    }

    public int status() {
        return status;
    }

    public String type() {
        return type;
    }

    public String code() {
        return code;
    }

    /** 引擎不可用（网络、超时、限流、5xx、鉴权失败）：计价降级，提交与冲回交给事件发布登记重试。 */
    public boolean unavailable() {
        return status == 0 || status == 401 || status == 403 || status == 429 || status >= 500;
    }

    /**
     * 渠道故障（计入熔断、触发计价冷却）：不可用里去掉“引擎响应不一致”——请求是通的，停调也救不了（变更 iteration-5 #450、#751）。
     */
    public boolean outage() {
        return unavailable() && !StripeTaxClient.INCONSISTENT.equals(type);
    }

    /** 收货地址无法定位税区。 */
    public boolean addressInvalid() {
        return code != null && (code.endsWith("location_invalid") || code.endsWith("address_invalid"));
    }

    /** 对象不存在（如计算已过期）。 */
    public boolean resourceMissing() {
        return status == 404 || "resource_missing".equals(code);
    }
}
