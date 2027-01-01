package com.yuanyuan.spi.instant;

import com.yuanyuan.common.Money;
import java.util.List;
import java.util.Objects;

/**
 * 询价结果。
 *
 * @param quotes 报出价的运力（可为空）
 * @param unavailable 报不出价的运力与原因
 */
public record InstantQuotes(List<Quote> quotes, List<Unavailable> unavailable) {

    public InstantQuotes {
        quotes = List.copyOf(quotes);
        unavailable = List.copyOf(unavailable);
    }

    /**
     * 一家运力的报价。
     *
     * @param price 预估运费
     * @param distanceMeters 配送距离（米），未知为空
     * @param quoteRef 下单时带回的报价凭据，没有为空
     */
    public record Quote(String courier, Money price, Integer distanceMeters, String quoteRef) {
        public Quote {
            Objects.requireNonNull(courier, "courier");
            Objects.requireNonNull(price, "price");
        }
    }

    /** @param reason {@link InstantReasons} */
    public record Unavailable(String courier, String reason) {
        public Unavailable {
            Objects.requireNonNull(reason, "reason");
        }
    }
}
