package com.yuanyuan.spi.supply;

/**
 * 取消的结果。
 *
 * @param result 已取消 / 已受理待确认（结果随后经事件或查询得知）/ 供应商拒绝（如已发货）
 * @param detail 说明（不得含个人信息）
 */
public record CancelOutcome(Result result, String detail) {

    public enum Result {
        CANCELLED,
        PENDING,
        REFUSED
    }

    public CancelOutcome {
        Models.required(result, "cancel.result");
        detail = Models.orEmpty(detail);
    }

    public static CancelOutcome cancelled() {
        return new CancelOutcome(Result.CANCELLED, "");
    }

    public static CancelOutcome pending() {
        return new CancelOutcome(Result.PENDING, "");
    }

    public static CancelOutcome refused(String detail) {
        return new CancelOutcome(Result.REFUSED, detail);
    }
}
