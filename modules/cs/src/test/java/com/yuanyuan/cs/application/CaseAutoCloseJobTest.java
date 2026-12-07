package com.yuanyuan.cs.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.cs.infrastructure.CaseMapper;
import com.yuanyuan.cs.infrastructure.CaseRow;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

/** 变更 iteration-5 #828：自动关单逐条隔离，一张关不掉不中断同批后面的。 */
class CaseAutoCloseJobTest {

    private static CaseRow row(String no) {
        CaseRow r = new CaseRow();
        r.caseNo = no;
        r.status = "RESOLVED";
        return r;
    }

    @Test
    void oneFailingCaseDoesNotStopTheRest() {
        CaseMapper cases = mock(CaseMapper.class);
        RequesterCaseService service = mock(RequesterCaseService.class);
        CaseRow bad = row("C1");
        CaseRow good = row("C2");
        when(cases.resolvedBefore(any(), anyInt())).thenReturn(List.of(bad, good));
        when(cases.waitingSince(any(), anyInt())).thenReturn(List.of());
        when(service.autoClose(bad)).thenThrow(new IllegalStateException("boom"));
        when(service.autoClose(good)).thenReturn(true);
        CaseAutoCloseJob job = new CaseAutoCloseJob(
                cases,
                service,
                mock(JobHeartbeat.class),
                mock(PlatformTransactionManager.class),
                Clock.fixed(Instant.parse("2026-12-07T00:00:00Z"), ZoneOffset.UTC));

        assertThat(job.sweep()).isEqualTo(1);
        verify(service).autoClose(good);
    }
}
