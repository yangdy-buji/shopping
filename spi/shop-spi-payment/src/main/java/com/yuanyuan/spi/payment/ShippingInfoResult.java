package com.yuanyuan.spi.payment;

/**
 * 发货信息上传结果（契约 1.2，cn-#36）。
 *
 * @param outcome 结果
 * @param code 渠道错误码（成功为空），如微信 errcode
 * @param message 渠道错误描述（不含个人信息）
 */
public record ShippingInfoResult(Outcome outcome, String code, String message) {

    public enum Outcome {
        /** 本次已上传。 */
        UPLOADED,
        /** 渠道已有发货信息（重复上传或内容没变），按成功处理。 */
        ALREADY_UPLOADED,
        /** 暂时失败（系统繁忙、令牌失效、网络），稍后重试。 */
        RETRY,
        /** 渠道拒绝（参数错误、订单不存在、付款人不符等），重试无用，需人工处理。 */
        REJECTED
    }

    public static ShippingInfoResult uploaded() {
        return new ShippingInfoResult(Outcome.UPLOADED, null, null);
    }

    public boolean done() {
        return outcome == Outcome.UPLOADED || outcome == Outcome.ALREADY_UPLOADED;
    }
}
