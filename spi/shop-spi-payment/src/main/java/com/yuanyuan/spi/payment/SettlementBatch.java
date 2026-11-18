package com.yuanyuan.spi.payment;

import java.time.LocalDate;
import java.util.List;

/** 渠道日结算批次（UTC 日）。 */
public record SettlementBatch(LocalDate day, List<SettlementLine> lines) {

    public SettlementBatch {
        lines = lines == null ? List.of() : List.copyOf(lines);
    }
}
