package com.yuanyuan.common.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TestDataTest {

    @Test
    void idsAndBizNosAreUnique() {
        Set<Long> ids = new HashSet<>();
        Set<String> nos = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            ids.add(TestData.nextId());
            ids.add(TestData.sequentialIds().nextId());
            nos.add(TestData.bizNo("P"));
        }
        assertThat(ids).hasSize(2000);
        assertThat(nos).hasSize(1000);
        assertThat(TestData.bizNo("AS", LocalDate.of(2026, 11, 3))).matches("AS261103\\d{4}");
    }

    @Test
    void contactDataNeverReachesRealPeople() {
        assertThat(TestData.email()).endsWith("@example.test");
        assertThat(TestData.usPhone()).matches("\\+141555501\\d{2}");
    }

    @Test
    void moneyAndQuantityFromStrings() {
        assertThat(TestData.usd("19.99").toPlainString()).isEqualTo("19.99");
        assertThat(TestData.qty("2").toString()).contains("2");
    }

    @Test
    void mutableClockAdvancesWithoutSleeping() {
        MutableClock clock = MutableClock.startingAtDefault();
        Instant start = clock.instant();
        clock.advance(Duration.ofMinutes(30));
        assertThat(Duration.between(start, clock.instant())).isEqualTo(Duration.ofMinutes(30));
        assertThat(clock.withZone(java.time.ZoneId.of("America/Los_Angeles")).instant())
                .isEqualTo(clock.instant());
        clock.set(start);
        assertThat(clock.instant()).isEqualTo(start);
    }
}
