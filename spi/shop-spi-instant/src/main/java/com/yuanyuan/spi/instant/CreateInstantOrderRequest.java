package com.yuanyuan.spi.instant;

import java.util.Objects;

/**
 * 下单。
 *
 * @param clientOrderNo 平台配送单号（1–50 位字母、数字、连字符、下划线），一次性使用，也是幂等键
 * @param courier 运力标准码
 * @param quoteRef 询价给的报价凭据，可空
 * @param pickupCode 骑手到店报的取件码（4 位数字），可空
 * @param remark 给骑手的备注，可空；不得写进买家没有同意告诉骑手的信息
 */
public record CreateInstantOrderRequest(
        String clientOrderNo, InstantDraft draft, String courier, String quoteRef, String pickupCode, String remark) {

    public CreateInstantOrderRequest {
        if (clientOrderNo == null || !clientOrderNo.matches("[A-Za-z0-9_-]{1,50}")) {
            throw new IllegalArgumentException("clientOrderNo must be 1-50 letters, digits, - or _");
        }
        Objects.requireNonNull(draft, "draft");
        if (courier == null || courier.isBlank()) {
            throw new IllegalArgumentException("courier is required");
        }
        if (pickupCode != null && !pickupCode.matches("\\d{4}")) {
            throw new IllegalArgumentException("pickupCode must be 4 digits");
        }
    }

    @Override
    public String toString() {
        return "CreateInstantOrderRequest[clientOrderNo=" + clientOrderNo + ", courier=" + courier + "]";
    }
}
