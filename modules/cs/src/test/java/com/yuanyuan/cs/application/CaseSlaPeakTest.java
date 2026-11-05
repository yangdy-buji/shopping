package com.yuanyuan.cs.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.cs.infrastructure.QueueMapper;
import com.yuanyuan.cs.infrastructure.SlaPolicyMapper;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 高峰档窗口按洛杉矶业务日判定（变更 iteration-5 #493）。 */
class CaseSlaPeakTest {

    final SysConfig config = mock(SysConfig.class);
    final CaseSla sla = new CaseSla(mock(SlaPolicyMapper.class), mock(QueueMapper.class), config);

    private void peak(String json) {
        when(config.get(CaseSla.PEAK)).thenReturn(Optional.ofNullable(json));
    }

    private static final String PEAK =
            "{\"multiplier\":2,\"windows\":[{\"from\":\"2026-11-27\",\"to\":\"2026-11-30\"}]}";

    @Test
    void insideWindowScales() {
        peak(PEAK);
        assertThat(sla.peakAdjusted(10, Instant.parse("2026-11-28T12:00:00Z"))).isEqualTo(20);
    }

    @Test
    void windowEdgesFollowLosAngelesDay() {
        peak(PEAK);
        // 11-27 07:59Z 在洛杉矶还是 11-26
        assertThat(sla.peakAdjusted(10, Instant.parse("2026-11-27T07:59:00Z"))).isEqualTo(10);
        assertThat(sla.peakAdjusted(10, Instant.parse("2026-11-27T08:00:00Z"))).isEqualTo(20);
        // 12-01 07:59Z 在洛杉矶还是 11-30
        assertThat(sla.peakAdjusted(10, Instant.parse("2026-12-01T07:59:00Z"))).isEqualTo(20);
        assertThat(sla.peakAdjusted(10, Instant.parse("2026-12-01T08:00:00Z"))).isEqualTo(10);
    }

    @Test
    void outsideWindowMissingOrBrokenConfigIsUnchanged() {
        peak(PEAK);
        assertThat(sla.peakAdjusted(10, Instant.parse("2026-10-01T12:00:00Z"))).isEqualTo(10);
        peak(null);
        assertThat(sla.peakAdjusted(10, Instant.parse("2026-11-28T12:00:00Z"))).isEqualTo(10);
        peak(" ");
        assertThat(sla.peakAdjusted(10, Instant.parse("2026-11-28T12:00:00Z"))).isEqualTo(10);
        peak("{not json");
        assertThat(sla.peakAdjusted(10, Instant.parse("2026-11-28T12:00:00Z"))).isEqualTo(10);
        peak("{\"multiplier\":2,\"windows\":[{\"from\":\"bad\",\"to\":\"bad\"}]}");
        assertThat(sla.peakAdjusted(10, Instant.parse("2026-11-28T12:00:00Z"))).isEqualTo(10);
    }
}
