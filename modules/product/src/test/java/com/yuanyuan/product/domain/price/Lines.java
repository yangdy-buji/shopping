package com.yuanyuan.product.domain.price;

import com.yuanyuan.common.Money;
import com.yuanyuan.product.api.PriceType;
import java.time.Instant;

/** 测试用价格行构造。 */
final class Lines {

    static final Instant T0 = Instant.parse("2026-11-10T12:00:00Z");

    private Lines() {}

    static Instant at(String iso) {
        return Instant.parse(iso);
    }

    static Money usd(String a) {
        return Money.usd(a);
    }

    static PriceLine regular(long id, String amount, Instant start, Instant end) {
        return new PriceLine(id, PriceType.REGULAR, usd(amount), start, end, PriceStatus.ACTIVE, null);
    }

    static PriceLine sale(long id, String amount, Instant start, Instant end) {
        return new PriceLine(id, PriceType.SALE, usd(amount), start, end, PriceStatus.SCHEDULED, null);
    }

    static PriceLine msrp(long id, String amount, MsrpVerifyStatus vs, Instant start, Instant end) {
        return new PriceLine(id, PriceType.MSRP, usd(amount), start, end, PriceStatus.ACTIVE, vs);
    }

    static PriceLine cost(long id, String amount, Instant start, Instant end) {
        return new PriceLine(id, PriceType.COST, usd(amount), start, end, PriceStatus.ACTIVE, null);
    }

    static PriceLine canceled(PriceLine l) {
        return new PriceLine(
                l.id(), l.type(), l.amount(), l.startAt(), l.endAt(), PriceStatus.CANCELED, l.msrpVerifyStatus());
    }
}
