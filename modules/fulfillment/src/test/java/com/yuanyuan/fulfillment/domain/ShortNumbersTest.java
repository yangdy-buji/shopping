package com.yuanyuan.fulfillment.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.Iterator;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 发货单号与包裹号的格式与撞号重试（变更 iteration-5 #1077）。 */
class ShortNumbersTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 30);

    @Test
    void prefixDayAndSixDigits() {
        assertThat(ShortNumbers.next("DL", DAY, bound -> 137_314, no -> false)).isEqualTo("DL261230137314");
        assertThat(ShortNumbers.next("PK", DAY, bound -> 7, no -> false)).isEqualTo("PK261230000007");
    }

    @Test
    void takesAnotherNumberWhenTheFirstIsTaken() {
        Iterator<Integer> randoms = List.of(1, 2).iterator();
        assertThat(ShortNumbers.next("DL", DAY, bound -> randoms.next(), "DL261230000001"::equals))
                .isEqualTo("DL261230000002");
    }

    @Test
    void failsInsteadOfReusingANumber() {
        assertThatThrownBy(() -> ShortNumbers.next("DL", DAY, bound -> 1, no -> true))
                .isInstanceOf(IllegalStateException.class);
    }
}
