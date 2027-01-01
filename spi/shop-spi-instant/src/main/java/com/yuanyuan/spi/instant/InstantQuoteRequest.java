package com.yuanyuan.spi.instant;

import java.util.List;
import java.util.Objects;

/** @param couriers 只询这些运力（标准码见 {@link InstantCouriers}）；为空时用连接参数里配置的全部运力 */
public record InstantQuoteRequest(InstantDraft draft, List<String> couriers) {

    public InstantQuoteRequest {
        Objects.requireNonNull(draft, "draft");
        couriers = couriers == null ? List.of() : List.copyOf(couriers);
    }
}
