package com.yuanyuan.report.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.report.domain.InventoryReconRules.CheckType;
import com.yuanyuan.report.domain.InventoryReconRules.Diff;
import com.yuanyuan.report.domain.InventoryReconRules.Key;
import com.yuanyuan.report.infrastructure.InventoryReconMapper;
import com.yuanyuan.report.infrastructure.readonly.InventoryReconQueries;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/** 早于本业务日、本次快照已不再出现的 OPEN 差异自动关闭（变更 iteration-5 #723）；仍出现的保持 OPEN。 */
class InventoryReconStaleTest {

    final InventoryReconMapper mapper = mock(InventoryReconMapper.class);
    final InventoryReconService service = new InventoryReconService(
            mock(InventoryReconQueries.class),
            mapper,
            () -> 1L,
            new StaticListableBeanFactory().getBeanProvider(io.micrometer.core.instrument.MeterRegistry.class),
            Clock.fixed(Instant.parse("2026-11-12T11:40:00Z"), ZoneOffset.UTC));

    static InventoryReconMapper.OpenKeyRow row(long id, String key) {
        InventoryReconMapper.OpenKeyRow r = new InventoryReconMapper.OpenKeyRow();
        r.id = id;
        r.diffKey = key;
        return r;
    }

    @Test
    void resolvesEarlierDiffsThatNoLongerAppear() {
        LocalDate day = LocalDate.of(2026, 11, 11);
        LocalDateTime now = LocalDateTime.of(2026, 11, 12, 11, 40);
        when(mapper.openBefore(day))
                .thenReturn(List.of(row(1, "COMMITTED:10:20"), row(2, "VALUATION:0:0"), row(3, "COMMITTED:11:20")));
        when(mapper.resolveIfOpen(eq(1L), any())).thenReturn(1);
        when(mapper.resolveIfOpen(eq(2L), any())).thenReturn(1);
        Diff still = new Diff(CheckType.COMMITTED, new Key(11, 20), BigDecimal.ZERO, BigDecimal.ONE, "");

        int n = service.resolveStale(day, List.of(still), now);

        assertThat(n).isEqualTo(2);
        verify(mapper).resolveIfOpen(1L, now);
        verify(mapper).resolveIfOpen(2L, now);
        verify(mapper, never()).resolveIfOpen(eq(3L), any());
    }
}
