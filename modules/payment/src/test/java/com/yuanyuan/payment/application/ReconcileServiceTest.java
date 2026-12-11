package com.yuanyuan.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.SettlementBatchView;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.SettlementLineView;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.events.payment.PayFlowRecorded;
import com.yuanyuan.payment.infrastructure.ChannelEventMapper;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import com.yuanyuan.payment.infrastructure.ReconcileMapper;
import com.yuanyuan.payment.infrastructure.ReconcileMapper.BatchRow;
import com.yuanyuan.payment.infrastructure.ReconcileMapper.DiffRow;
import com.yuanyuan.payment.infrastructure.ReconcileMapper.LineRow;
import com.yuanyuan.payment.infrastructure.RefundMapper;
import com.yuanyuan.payment.infrastructure.RefundRows.PayFlowRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/** 渠道日对账（切片 P A18，变更 iteration-4 #363–#365）：逐笔比对、自动补单、跨日待复核、提现补写与差异双人复核。 */
class ReconcileServiceTest {

    static final LocalDate DAY = LocalDate.parse("2026-11-20");

    final ReconcileMapper rec = mock(ReconcileMapper.class);
    final PayTransactionMapper txns = mock(PayTransactionMapper.class);
    final PayOrderMapper orders = mock(PayOrderMapper.class);
    final RefundMapper refunds = mock(RefundMapper.class);
    final ChannelPaymentApi channels = mock(ChannelPaymentApi.class);
    final ChannelEventMapper flowWriter = mock(ChannelEventMapper.class);
    final List<Object> events = new CopyOnWriteArrayList<>();
    final List<DiffRow> diffs = new ArrayList<>();
    ReconcileService service;
    BatchRow batch;

    @BeforeEach
    void setUp() {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        AtomicLong ids = new AtomicLong(100);
        PaySupport s = new PaySupport(
                ids::incrementAndGet,
                Clock.fixed(Instant.parse("2026-11-21T03:00:00Z"), ZoneOffset.UTC),
                events::add,
                flowWriter,
                tm);
        ReconcileDiffs diffRecorder = new ReconcileDiffs(s, rec);
        ReconcileMatcher matcher = new ReconcileMatcher(
                s,
                rec,
                txns,
                orders,
                refunds,
                channels,
                mock(PaymentResultProcessor.class),
                mock(RefundEngine.class),
                diffRecorder);
        service = new ReconcileService(s, rec, channels, matcher, diffRecorder);
        batch = new BatchRow();
        batch.id = 9L;
        batch.provider = "stripe";
        batch.settleDate = DAY;
        when(rec.findBatch("stripe", DAY)).thenReturn(batch);
        when(rec.insertDiffIgnore(any())).thenAnswer(inv -> {
            diffs.add(inv.getArgument(0));
            return 1;
        });
        when(flowWriter.insertFlowIgnore(any())).thenReturn(1);
    }

    static SettlementLineView line(String ref, String btxn, String type, String gross, String fee, String category) {
        Money g = Money.usd(gross);
        Money f = Money.usd(fee);
        return new SettlementLineView(
                ref, btxn, type, g, f, g.minus(f), Instant.parse("2026-11-20T12:00:00Z"), category, null);
    }

    static PayFlowRow flow(String flowNo, String type, String ref, String amount) {
        PayFlowRow f = new PayFlowRow();
        f.flowNo = flowNo;
        f.type = type;
        f.channelRef = ref;
        f.amount = new BigDecimal(amount);
        f.currency = "USD";
        f.provider = "stripe";
        f.reconciled = false;
        return f;
    }

    void fetch(SettlementLineView... lines) {
        when(channels.fetchSettlement("stripe", DAY))
                .thenReturn(new SettlementBatchView("stripe", DAY, List.of(lines)));
        List<LineRow> rows = new ArrayList<>();
        long id = 1;
        for (SettlementLineView v : lines) {
            LineRow l = new LineRow();
            l.id = id++;
            l.batchId = 9L;
            l.provider = "stripe";
            l.channelRef = v.channelRef();
            l.balanceTxnId = v.balanceTxnId();
            l.type = v.type();
            l.category = v.reportingCategory();
            l.grossAmount = v.gross().amount();
            l.feeAmount = v.fee().amount();
            l.netAmount = v.net().amount();
            l.currency = "USD";
            rows.add(l);
        }
        when(rec.lines(9L)).thenReturn(rows);
    }

    @Test
    void chargeMatchesAndMissingFeeIsRecordedFromSettlement() {
        fetch(line("ch_1", "txn_1", "CHARGE", "109.59", "3.48", "charge"));
        when(rec.findFlow("stripe", "ch_1", "COLLECT")).thenReturn(flow("FL1", "COLLECT", "ch_1", "109.59"));
        PayTransactionRow t = new PayTransactionRow();
        t.txnNo = "TXN1";
        t.payNo = "PAY1";
        when(txns.findByCharge("stripe", "ch_1")).thenReturn(t);
        PayOrderRow o = new PayOrderRow();
        o.parentOrderNo = "PO1";
        when(orders.findByPayNo("PAY1")).thenReturn(o);
        // 第一次查 FEE 不存在，补写后存在
        when(rec.findFlow("stripe", "ch_1", "FEE")).thenReturn(null, flow("FL2", "FEE", "ch_1", "3.48"));

        var v = service.runReconcile("stripe", DAY);

        verify(rec).markReconciled("FL1");
        verify(rec).markReconciled("FL2");
        PayFlowRecorded fee = (PayFlowRecorded) events.getFirst();
        assertThat(fee.type()).isEqualTo("FEE");
        assertThat(fee.direction()).isEqualTo(-1);
        assertThat(fee.amount()).isEqualTo(Money.usd("3.48"));
        assertThat(fee.channelRef()).isEqualTo("ch_1");
        assertThat(diffs).singleElement().satisfies(d -> {
            assertThat(d.status).isEqualTo("AUTO_FIXED");
            assertThat(d.flowType).isEqualTo("FEE");
        });
        assertThat(v).isNotNull();
        verify(rec).updateBatch(eq(9L), eq("RECONCILED"), eq(1), eq(0), eq(1), any(), any(), any(), any());
    }

    @Test
    void missingRefundWaitsForNextDayAndAmountMismatchIsOpen() {
        fetch(
                line("re_1", "txn_r", "REFUND", "-10.99", "0", "refund"),
                line("ch_2", "txn_c", "CHARGE", "50.00", "0", "charge"));
        when(rec.findFlow("stripe", "ch_2", "COLLECT")).thenReturn(flow("FL3", "COLLECT", "ch_2", "49.00"));

        service.runReconcile("stripe", DAY);

        assertThat(diffs)
                .extracting(d -> d.diffType + ":" + d.status)
                .containsExactly("CHANNEL_ONLY:PENDING_NEXT_DAY", "AMOUNT_MISMATCH:OPEN");
        assertThat(diffs.get(0).recheckOn).isEqualTo(DAY.plusDays(1));
        assertThat(diffs.get(1).dueAt).isNotNull();
        verify(rec, never()).markReconciled("FL3");
    }

    @Test
    void payoutIsRecordedAndLocalOnlyFlowsWait() {
        fetch(line("po_1", "txn_p", "PAYOUT", "-500.00", "0", "payout"));
        when(rec.findFlow("stripe", "po_1", "PAYOUT")).thenReturn(null, flow("FL4", "PAYOUT", "po_1", "500.00"));
        when(rec.unreconciledFlows(eq("stripe"), any(), any()))
                .thenReturn(List.of(flow("FL5", "COLLECT", "ch_9", "20.00")));

        service.runReconcile("stripe", DAY);

        PayFlowRecorded payout = (PayFlowRecorded) events.getFirst();
        assertThat(payout.type()).isEqualTo("PAYOUT");
        assertThat(payout.direction()).isEqualTo(-1);
        verify(rec).markReconciled("FL4");
        assertThat(diffs).singleElement().satisfies(d -> {
            assertThat(d.diffType).isEqualTo("LOCAL_ONLY");
            assertThat(d.status).isEqualTo("PENDING_NEXT_DAY");
            assertThat(d.flowNo).isEqualTo("FL5");
        });
    }

    @Test
    void dueRechecksResolveWhenMatchedOtherwiseOpen() {
        fetch();
        DiffRow matched = new DiffRow();
        matched.id = 1L;
        matched.provider = "stripe";
        matched.diffType = "LOCAL_ONLY";
        matched.flowType = "COLLECT";
        matched.channelRef = "ch_9";
        DiffRow still = new DiffRow();
        still.id = 2L;
        still.provider = "stripe";
        still.diffType = "CHANNEL_ONLY";
        still.flowType = "REFUND";
        still.channelRef = "re_9";
        still.channelAmount = new BigDecimal("5.00");
        when(rec.dueRechecks("stripe", DAY)).thenReturn(List.of(matched, still));
        PayFlowRow done = flow("FL5", "COLLECT", "ch_9", "20.00");
        done.reconciled = true;
        when(rec.findFlow("stripe", "ch_9", "COLLECT")).thenReturn(done);

        service.runReconcile("stripe", DAY);

        verify(rec).settleRecheck(eq(1L), eq("RESOLVED"), eq("MATCHED_NEXT_DAY"), any(), any(), any());
        verify(rec).settleRecheck(eq(2L), eq("OPEN"), any(), any(), any(), any());
    }

    @Test
    void channelFailureMarksBatchFailed() {
        when(channels.fetchSettlement("stripe", DAY))
                .thenThrow(new BizException(
                        com.yuanyuan.channel.payment.api.ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE));
        assertThatThrownBy(() -> service.runReconcile("stripe", DAY))
                .hasFieldOrPropertyWithValue("code", "PAY_CHANNEL_UNAVAILABLE");
        verify(rec).updateBatch(eq(9L), eq("FAILED"), eq(0), eq(0), eq(0), anyString(), any(), any(), any());
        assertThatThrownBy(() -> service.runReconcile("stripe", LocalDate.parse("2026-11-21")))
                .hasFieldOrPropertyWithValue("code", "PAY_RECONCILE_INVALID");
        assertThatThrownBy(() -> service.runReconcile("adyen", DAY))
                .hasFieldOrPropertyWithValue("code", "PAY_RECONCILE_INVALID");
    }

    @Test
    void manualResolutionNeedsADifferentReviewer() {
        DiffRow d = new DiffRow();
        d.id = 5L;
        d.status = "RESOLVING";
        d.resolvedBy = 3L;
        d.proposedStatus = "IGNORED";
        when(rec.lockDiff(5L)).thenReturn(d);
        when(rec.findDiff(5L)).thenReturn(d);
        assertThatThrownBy(() -> service.approveDiffResolution(5L, true, 3L))
                .hasFieldOrPropertyWithValue("code", "PAY_REVIEW_REQUIRED");
        when(rec.review(eq(5L), eq("IGNORED"), eq(4L), eq(4L), any(), any(), any()))
                .thenReturn(1);
        service.approveDiffResolution(5L, true, 4L);
        verify(rec).review(eq(5L), eq("IGNORED"), eq(4L), eq(4L), any(), any(), any());

        when(rec.requestResolve(anyLong(), anyString(), anyString(), anyLong(), any()))
                .thenReturn(0);
        when(rec.lockDiff(6L)).thenReturn(d);
        assertThatThrownBy(() -> service.resolveDiff(6L, false, "checked in dashboard", 3L))
                .hasFieldOrPropertyWithValue("code", "PAY_RECONCILE_DIFF_STATE");
    }
}
