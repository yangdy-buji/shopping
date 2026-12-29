package com.yuanyuan.spi.payment;

import java.util.Objects;

/**
 * 建商家收款账户（契约 1.4，#1068）。
 *
 * @param sellerRef 平台商家号，兼作幂等键
 * @param email 商家联系邮箱（个人信息，不进日志）
 * @param displayName 店铺名
 * @param country 商家所在国家，ISO 3166-1 两位码
 */
public record PayoutAccountRequest(String sellerRef, String email, String displayName, String country) {

    public PayoutAccountRequest {
        Objects.requireNonNull(sellerRef, "sellerRef");
        Objects.requireNonNull(country, "country");
    }

    @Override
    public String toString() {
        return "PayoutAccountRequest[sellerRef=" + sellerRef + ", country=" + country + "]";
    }
}
