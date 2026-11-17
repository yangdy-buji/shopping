package com.yuanyuan.spi.payment;

/**
 * @param confirmationToken 前端生成的确认令牌（PayPal 为已批准的订单号）；使用已保存的卡时为空
 */
public record ConfirmRequest(String txnNo, String channelPaymentId, String confirmationToken) {

    /** 令牌是一次性凭据，不进日志。 */
    @Override
    public String toString() {
        return "ConfirmRequest[txnNo=" + txnNo + ", channelPaymentId=" + channelPaymentId + ", confirmationToken="
                + (confirmationToken == null ? null : "***") + "]";
    }
}
