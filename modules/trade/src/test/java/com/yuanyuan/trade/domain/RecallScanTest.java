package com.yuanyuan.trade.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.trade.domain.RecallScan.Hit;
import com.yuanyuan.trade.domain.RecallScan.Plan;
import com.yuanyuan.trade.domain.RecallScan.Status;
import java.util.List;
import org.junit.jupiter.api.Test;

class RecallScanTest {

    @Test
    void paidOrdersAreNotifiedPerOrderUnpaidParentsAreClosedClosedOrdersIgnored() {
        Plan p = RecallScan.plan(List.of(
                new Hit(10, "O1", 100, 7, 1, "WAIT_SHIP", "P1"),
                new Hit(11, "O1", 101, 7, 1, "WAIT_SHIP", "P1"),
                new Hit(12, "O2", 100, 8, 1, "COMPLETED", "P2"),
                new Hit(13, "O3", 100, 9, 1, "WAIT_PAY", "P3"),
                new Hit(14, "O4", 100, 9, 1, "WAIT_PAY", "P3"),
                new Hit(15, "O5", 100, 9, 1, "CLOSED", "P5"),
                new Hit(16, "O6", 100, 9, 1, "SHIPPED", "P6")));
        assertThat(p.notices()).extracting(RecallScan.Notice::orderNo).containsExactly("O1", "O2", "O6");
        assertThat(p.notices().getFirst().items()).hasSize(2);
        assertThat(p.notices().getFirst().userId()).isEqualTo(7);
        assertThat(p.unpaidParents()).containsExactly("P3");
        assertThat(p.lastItemId()).isEqualTo(16);
        assertThat(RecallScan.plan(List.of()).lastItemId()).isNull();
    }

    @Test
    void twoRoundsThenDone() {
        assertThat(RecallScan.afterScanExhausted()).isEqualTo(Status.NOTIFYING);
        assertThat(RecallScan.afterSendDrained(1, false)).isEqualTo(new RecallScan.Next(Status.NOTIFYING, 1));
        assertThat(RecallScan.afterSendDrained(1, true)).isEqualTo(new RecallScan.Next(Status.SCANNING, 2));
        assertThat(RecallScan.afterSendDrained(2, false)).isEqualTo(new RecallScan.Next(Status.DONE, 2));
        assertThat(RecallScan.afterSendDrained(2, true)).isEqualTo(new RecallScan.Next(Status.DONE, 2));
    }

    @org.junit.jupiter.api.Test
    void plainBlockOnlyRegistersOrdersWaitingToShip() {
        Plan p = RecallScan.plan(
                List.of(
                        new RecallScan.Hit(1, "W", 10, 1, 1, "WAIT_SHIP", "PW"),
                        new RecallScan.Hit(2, "S", 10, 1, 1, "SHIPPED", "PS"),
                        new RecallScan.Hit(3, "C", 10, 1, 1, "COMPLETED", "PC"),
                        new RecallScan.Hit(4, "U", 10, 1, 1, "WAIT_PAY", "PU"),
                        new RecallScan.Hit(5, "X", 10, 1, 1, "CLOSED", "PX")),
                RecallScan.Kind.BLOCK);
        assertThat(p.notices()).extracting(RecallScan.Notice::orderNo).containsExactly("W");
        assertThat(p.unpaidParents()).containsExactly("PU");
        assertThat(p.lastItemId()).isEqualTo(5L);
    }
}
