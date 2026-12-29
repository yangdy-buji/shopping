package com.yuanyuan.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.payment.domain.SplitAllocation.Slot;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class SplitAllocationTest {

    private static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    private static Slot slot(String target, String min, String max) {
        return new Slot(d(target), d(min), d(max));
    }

    @Test
    void eachOrderPaysItsOwnShareWhenNothingElseIsOnTheBill() {
        assertThat(SplitAllocation.allocate(d("130"), List.of(slot("90", "70", "99"), slot("40", "35", "49"))))
                .contains(List.of(d("90"), d("40")));
    }

    @Test
    void adjustmentsAreTakenFromOrdersThatStillHaveRoom() {
        // 扣 25：第一笔最多让到 70，余下 5 由第二笔出
        assertThat(SplitAllocation.allocate(d("105"), List.of(slot("90", "70", "99"), slot("40", "35", "49"))))
                .contains(List.of(d("70"), d("35")));
        // 加 12：第一笔加到冻结上限 99，余下 3 给第二笔
        assertThat(SplitAllocation.allocate(d("142"), List.of(slot("90", "70", "99"), slot("40", "35", "49"))))
                .contains(List.of(d("99"), d("43")));
    }

    @Test
    void refusesWhatTheChannelCannotDo() {
        assertThat(SplitAllocation.allocate(d("104.99"), List.of(slot("90", "70", "99"), slot("40", "35", "49"))))
                .isEmpty();
        assertThat(SplitAllocation.allocate(d("148.01"), List.of(slot("90", "70", "99"), slot("40", "35", "49"))))
                .isEmpty();
        assertThat(SplitAllocation.allocate(d("1"), List.of())).isEmpty();
    }
}
