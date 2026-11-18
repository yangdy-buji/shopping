package com.yuanyuan.spi.supply;

import java.util.List;

/**
 * 运费试算请求。只带目的地的国家、州与邮编，不带收件人。
 *
 * @param shipFromCountry 发货国家（可空）
 * @param destCountry 目的国家
 * @param destState 目的州（可空）
 * @param destPostalCode 目的邮编（可空）
 * @param lines 行
 */
public record QuoteRequest(
        String shipFromCountry, String destCountry, String destState, String destPostalCode, List<PurchaseLine> lines) {

    public QuoteRequest {
        shipFromCountry = Models.orEmpty(shipFromCountry);
        Models.text(destCountry, "destCountry");
        destState = Models.orEmpty(destState);
        destPostalCode = Models.orEmpty(destPostalCode);
        lines = Models.nonEmpty(lines, "lines");
    }
}
