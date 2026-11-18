package com.yuanyuan.spi.supply;

/**
 * 拒单原因（{@link SubmitOutcome.Rejected}）。
 *
 * @param code 标准原因码
 * @param rawCode 供应商原始错误码（排查用）
 * @param detail 说明（不得含个人信息）
 */
public record RejectReason(RejectReasonCode code, String rawCode, String detail) {

    public RejectReason {
        Models.required(code, "reject.code");
        rawCode = Models.orEmpty(rawCode);
        detail = Models.orEmpty(detail);
    }

    public static RejectReason of(RejectReasonCode code) {
        return new RejectReason(code, "", "");
    }
}
