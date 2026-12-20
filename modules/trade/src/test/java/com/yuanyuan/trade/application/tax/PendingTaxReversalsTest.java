package com.yuanyuan.trade.application.tax;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.Money;
import com.yuanyuan.trade.infrastructure.TaxRecalcMapper;
import com.yuanyuan.trade.infrastructure.TaxRecalcRow;
import com.yuanyuan.trade.infrastructure.TaxReversePendingMapper;
import com.yuanyuan.trade.infrastructure.TaxReversePendingRow;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 估算税子单在补算提交前的冲回：先记待办，提交后补发（全局 review 2026-12-19 C-04，变更 iteration-5 #1028）。 */
class PendingTaxReversalsTest {

    final TaxReversePendingMapper pending = mock(TaxReversePendingMapper.class);
    final TaxRecalcMapper recalc = mock(TaxRecalcMapper.class);
    final TaxProvider tax = mock(TaxProvider.class);
    String maxAttempts;
    final PendingTaxReversals reversals = new PendingTaxReversals(
            pending,
            recalc,
            tax,
            key -> Optional.ofNullable(maxAttempts),
            () -> 99L,
            Clock.fixed(Instant.parse("2026-12-19T00:00:00Z"), ZoneOffset.UTC));

    static final List<TaxProvider.TaxReverseLine> LINES = List.of(
            new TaxProvider.TaxReverseLine("L1", Money.usd("27.91"), Money.usd("2.07")),
            new TaxProvider.TaxReverseLine("SHIPPING:S1", Money.usd("5.99"), Money.usd("0.00")));

    static TradeOrderRow order(boolean estimated) {
        TradeOrderRow o = new TradeOrderRow();
        o.orderNo = "S1";
        o.taxEstimated = estimated;
        return o;
    }

    void recalcStatus(String... statuses) {
        TaxRecalcRow[] rows = new TaxRecalcRow[statuses.length];
        for (int i = 0; i < statuses.length; i++) {
            rows[i] = new TaxRecalcRow();
            rows[i].status = statuses[i];
        }
        if (rows.length == 1) {
            when(recalc.selectOne(any())).thenReturn(rows[0]);
        } else {
            when(recalc.selectOne(any())).thenReturn(rows[0], java.util.Arrays.copyOfRange(rows, 1, rows.length));
        }
    }

    static TaxReversePendingRow stored(long id, String refNo, int attempts, String json) {
        TaxReversePendingRow r = new TaxReversePendingRow();
        r.id = id;
        r.orderNo = "S1";
        r.refNo = refNo;
        r.attempts = attempts;
        r.linesJson = json;
        return r;
    }

    @Test
    void ordinaryAndCommittedOrdersReverseDirectly() {
        reversals.reverseOrDefer(order(false), "RF1", LINES);
        verify(tax).reverse("S1", "RF1", LINES);

        recalcStatus("COMMITTED");
        reversals.reverseOrDefer(order(true), "RF2", LINES);
        verify(tax).reverse("S1", "RF2", LINES);
        verify(pending, never()).defer(any());
    }

    @Test
    void estimatedOrderNotYetCommittedIsDeferredAndReplayedExactly() {
        recalcStatus("QUOTED");
        reversals.reverseOrDefer(order(true), "RF1", LINES);

        verify(tax, never()).reverse(any(), any(), any());
        ArgumentCaptor<TaxReversePendingRow> row = ArgumentCaptor.forClass(TaxReversePendingRow.class);
        verify(pending).defer(row.capture());
        assertThat(row.getValue().orderNo).isEqualTo("S1");
        assertThat(row.getValue().refNo).isEqualTo("RF1");
        // 存下来的行读回来与原来一致（金额、币种、行键）
        assertThat(PendingTaxReversals.lines(row.getValue())).isEqualTo(LINES);

        // 补算提交后补发：同一个幂等键、同样的行
        when(pending.pendingOf("S1")).thenReturn(List.of(stored(1, "RF1", 0, row.getValue().linesJson)));
        when(pending.markDone(eq(1L), any())).thenReturn(1);
        assertThat(reversals.flush("S1")).isEqualTo(1);
        verify(tax).reverse("S1", "RF1", LINES);
    }

    @Test
    void commitRacingWithDeferIsFlushedRightAway() {
        // 登记前还没提交、登记后已提交：提交那次补发没看到这一行，登记方自己补
        recalcStatus("QUOTED", "COMMITTED");
        when(pending.defer(any())).thenReturn(1);
        when(pending.pendingOf("S1")).thenAnswer(inv -> {
            ArgumentCaptor<TaxReversePendingRow> row = ArgumentCaptor.forClass(TaxReversePendingRow.class);
            verify(pending).defer(row.capture());
            return List.of(stored(1, "RF1", 0, row.getValue().linesJson));
        });
        reversals.reverseOrDefer(order(true), "RF1", LINES);
        verify(tax).reverse("S1", "RF1", LINES);
        verify(pending).markDone(eq(1L), any());
    }

    @Test
    void failedReplayStaysPendingThenGivesUpAfterConfiguredAttempts() {
        String json = "[{\"lineRef\":\"L1\",\"taxable\":\"1.00\",\"tax\":\"0.10\",\"currency\":\"USD\"}]";
        doThrow(new IllegalStateException("tax down")).when(tax).reverse(any(), any(), any());

        when(pending.pendingOf("S1")).thenReturn(List.of(stored(1, "RF1", 0, json)));
        assertThat(reversals.flush("S1")).isZero();
        verify(pending).markAttemptFailed(eq(1L), eq("PENDING"), eq("tax down"), any());

        // 阈值可调：配成 3 次，第 3 次失败转 FAILED
        maxAttempts = "3";
        when(pending.pendingOf("S1")).thenReturn(List.of(stored(1, "RF1", 2, json)));
        reversals.flush("S1");
        verify(pending).markAttemptFailed(eq(1L), eq("FAILED"), eq("tax down"), any());
        verify(pending, never()).markDone(anyLong(), any());
    }

    @Test
    void oneFailureDoesNotBlockTheOthersAndSweepCoversReadyOrders() {
        String json = "[{\"lineRef\":\"L1\",\"taxable\":\"1.00\",\"tax\":\"0.10\",\"currency\":\"USD\"}]";
        when(pending.ordersReadyToFlush(anyInt())).thenReturn(List.of("S1"));
        when(pending.pendingOf("S1")).thenReturn(List.of(stored(1, "RF1", 0, json), stored(2, "RF2", 0, json)));
        doThrow(new IllegalStateException("bad line")).when(tax).reverse(eq("S1"), eq("RF1"), any());
        when(pending.markDone(eq(2L), any())).thenReturn(1);
        assertThat(reversals.flushCommitted()).isEqualTo(1);
        verify(pending).markAttemptFailed(eq(1L), eq("PENDING"), eq("bad line"), any());
        verify(pending).markDone(eq(2L), any());
    }

    @Test
    void directReverseFailureStillPropagatesForEventRetry() {
        doThrow(new IllegalStateException("tax down")).when(tax).reverse(any(), any(), any());
        assertThatThrownBy(() -> reversals.reverseOrDefer(order(false), "RF1", LINES))
                .isInstanceOf(IllegalStateException.class);
    }

    private static int anyInt() {
        return org.mockito.ArgumentMatchers.anyInt();
    }
}
