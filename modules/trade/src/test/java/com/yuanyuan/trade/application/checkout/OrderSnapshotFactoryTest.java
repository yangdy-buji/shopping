package com.yuanyuan.trade.application.checkout;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

/** 下单快照纯函数（review 从 OrderPlacementService 拆出后补充）。 */
class OrderSnapshotFactoryTest {

    @Test
    void promisedShipByIsTheEndOfTheLosAngelesBusinessDayInUtc() {
        // 冬令时 PST = UTC−8：12-01 当天 23:59:59.999 PST = 12-02 07:59:59.999 UTC
        assertThat(OrderSnapshotFactory.promisedShipBy(LocalDate.of(2026, 12, 1)))
                .isEqualTo(LocalDateTime.of(2026, 12, 2, 7, 59, 59, 999_000_000));
        // 夏令时 PDT = UTC−7
        assertThat(OrderSnapshotFactory.promisedShipBy(LocalDate.of(2026, 7, 1)))
                .isEqualTo(LocalDateTime.of(2026, 7, 2, 6, 59, 59, 999_000_000));
    }

    @Test
    void missingReturnPolicyFreezesANoReturnPolicy() {
        assertThat(OrderSnapshotFactory.afterSalePolicy(null)).contains("\"returnDays\":0");
    }
}
