package com.yuanyuan.spi.payment;

/**
 * 转账或撤回的结果（契约 1.4，#1068）。
 *
 * @param channelId 成功时的渠道单号
 * @param code 渠道错误码，成功为空
 */
public record PayoutResult(Outcome outcome, String channelId, String code) {

    public enum Outcome {
        DONE,
        /** 转账时平台余额不足，撤回时商家余额不足；余额够了可再试。 */
        INSUFFICIENT_BALANCE,
        /** 渠道拒绝（账户停用、金额不符等），要人工处理。 */
        REJECTED
    }

    public static PayoutResult done(String channelId) {
        return new PayoutResult(Outcome.DONE, channelId, null);
    }
}
