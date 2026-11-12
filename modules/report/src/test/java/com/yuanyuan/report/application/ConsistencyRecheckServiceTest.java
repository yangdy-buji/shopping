package com.yuanyuan.report.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.report.api.ConsistencyReviewApi.RecheckCommand;
import com.yuanyuan.report.api.ConsistencyReviewApi.RecheckResult;
import com.yuanyuan.report.api.ConsistencyReviewApi.ResolvedDiff;
import com.yuanyuan.report.api.ReportError;
import com.yuanyuan.report.domain.ConsistencyRules;
import com.yuanyuan.report.infrastructure.ReportMapper;
import com.yuanyuan.report.infrastructure.ReportMapper.OpenDiffRow;
import com.yuanyuan.report.infrastructure.readonly.CrossModuleQueries;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 存量 OPEN 巡检差异按现行规则复核（UAT E17，变更 iteration-5 #721）：不再命中的条件更新为 RESOLVED 并返回给调用方记审计，仍命中的保持 OPEN。 */
class ConsistencyRecheckServiceTest {

    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-11T13:00:00Z"), ZoneOffset.UTC);
    static final BigDecimal PAY = new BigDecimal("41.16");

    final CrossModuleQueries queries = mock(CrossModuleQueries.class);
    final ReportMapper mapper = mock(ReportMapper.class);
    final SysConfig config = key -> Optional.empty();
    final ConsistencyRecheckService service = new ConsistencyRecheckService(queries, mapper, config, CLOCK);

    static ConsistencyRules.Facts closedVoucher(boolean redeemed) {
        return new ConsistencyRules.Facts(
                "CLOSED",
                "PAID",
                null,
                PAY,
                PAY,
                "FULL",
                PAY,
                Instant.parse("2026-11-04T16:35:26Z"),
                null,
                null,
                null,
                null,
                null,
                null,
                1,
                false,
                0,
                false,
                false,
                List.of(),
                ConsistencyRules.CrossFacts.NONE,
                BigDecimal.ZERO,
                new ConsistencyRules.VirtualFact(1, 0, redeemed, true),
                null,
                FulfillmentType.VOUCHER);
    }

    static OpenDiffRow row(long id, String orderNo) {
        OpenDiffRow r = new OpenDiffRow();
        r.id = id;
        r.businessDay = LocalDate.of(2026, 11, 4);
        r.checkNo = 4;
        r.orderNo = orderNo;
        return r;
    }

    @Test
    void resolvesOnlyDiffsTheCurrentRulesNoLongerFlag() {
        when(mapper.openConsistency(4, ConsistencyRecheckService.BATCH))
                .thenReturn(List.of(row(1, "S1"), row(2, "S2"), row(3, "S3")));
        when(queries.consistencyFacts("S1")).thenReturn(Optional.of(closedVoucher(false)));
        when(queries.consistencyFacts("S2")).thenReturn(Optional.of(closedVoucher(true)));
        when(queries.consistencyFacts("S3")).thenReturn(Optional.empty());
        when(mapper.resolveConsistency(eq(1L), any())).thenReturn(1);

        RecheckResult r = service.recheck(new RecheckCommand(4, "E17 rule fix"));

        assertThat(r.checked()).isEqualTo(3);
        assertThat(r.resolvedDiffs()).containsExactly(new ResolvedDiff(1, 4, "S1", LocalDate.of(2026, 11, 4)));
        assertThat(r.stillOpen()).isEqualTo(1);
        assertThat(r.skipped()).isEqualTo(1);
        verify(mapper).resolveConsistency(eq(1L), any());
        verify(mapper, never()).resolveConsistency(eq(2L), any());
        verify(mapper, never()).resolveConsistency(eq(3L), any());
    }

    @Test
    void concurrentlyHandledDiffIsNotReportedAsResolved() {
        when(mapper.openConsistency(4, ConsistencyRecheckService.BATCH)).thenReturn(List.of(row(1, "S1")));
        when(queries.consistencyFacts("S1")).thenReturn(Optional.of(closedVoucher(false)));
        when(mapper.resolveConsistency(eq(1L), any())).thenReturn(0);

        RecheckResult r = service.recheck(new RecheckCommand(4, "again"));

        assertThat(r.resolvedDiffs()).isEmpty();
    }

    @Test
    void factLoadingFailureKeepsTheDiffOpenAndContinues() {
        when(mapper.openConsistency(4, ConsistencyRecheckService.BATCH))
                .thenReturn(List.of(row(1, "S1"), row(2, "S2")));
        when(queries.consistencyFacts("S1")).thenThrow(new IllegalStateException("read-only pool exhausted"));
        when(queries.consistencyFacts("S2")).thenReturn(Optional.of(closedVoucher(false)));
        when(mapper.resolveConsistency(eq(2L), any())).thenReturn(1);

        RecheckResult r = service.recheck(new RecheckCommand(4, "retry"));

        assertThat(r.skipped()).isEqualTo(1);
        assertThat(r.resolvedDiffs()).extracting(ResolvedDiff::orderNo).containsExactly("S2");
        verify(mapper, never()).resolveConsistency(eq(1L), any());
    }

    @Test
    void timeDependentChecksCannotBeRechecked() {
        assertThatThrownBy(() -> service.recheck(new RecheckCommand(11, "x")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ReportError.REPORT_RECHECK_UNSUPPORTED);
        assertThatThrownBy(() -> service.recheck(new RecheckCommand(4, " "))).isInstanceOf(BizException.class);
        verify(mapper, never()).openConsistency(any(Integer.class), anyLong());
    }
}
