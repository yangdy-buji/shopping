package com.yuanyuan.spi.supply;

/**
 * 改址的结果。
 *
 * @param result 已更新 / 已受理待确认 / 供应商拒绝（如已出库）
 * @param detail 说明（不得含个人信息）
 */
public record AddressOutcome(Result result, String detail) {

    public enum Result {
        UPDATED,
        PENDING,
        REFUSED
    }

    public AddressOutcome {
        Models.required(result, "address.result");
        detail = Models.orEmpty(detail);
    }

    public static AddressOutcome updated() {
        return new AddressOutcome(Result.UPDATED, "");
    }

    public static AddressOutcome refused(String detail) {
        return new AddressOutcome(Result.REFUSED, detail);
    }
}
