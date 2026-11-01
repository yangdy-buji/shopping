package com.yuanyuan.config.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.config.FlagContext;
import com.yuanyuan.config.infrastructure.FeatureFlagMapper;
import com.yuanyuan.config.infrastructure.FeatureFlagRow;
import com.yuanyuan.config.infrastructure.SysConfigMapper;
import com.yuanyuan.config.infrastructure.SysConfigRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class DbConfigTest {

    static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-11-02T00:00:00Z");

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static SysConfigRow cfg(String k, String v) {
        SysConfigRow r = new SysConfigRow();
        r.configKey = k;
        r.configValue = v;
        return r;
    }

    private static FeatureFlagRow flag(String k, boolean enabled, String rules) {
        FeatureFlagRow r = new FeatureFlagRow();
        r.flagKey = k;
        r.enabled = enabled;
        r.rules = rules;
        return r;
    }

    @Test
    void sysConfigReadsTypedValuesWithDefaultsAndCaches() {
        SysConfigMapper mapper = mock(SysConfigMapper.class);
        when(mapper.selectList(any())).thenReturn(List.of(cfg("trade.payment-timeout", "15m"), cfg("n", " 3 ")));
        MutableClock clock = new MutableClock();
        DbSysConfig config = new DbSysConfig(mapper, clock);

        assertThat(config.getDuration("trade.payment-timeout", Duration.ofMinutes(30)))
                .isEqualTo(Duration.ofMinutes(15));
        assertThat(config.getInt("n", 0)).isEqualTo(3);
        assertThat(config.getString("missing", "dft")).isEqualTo("dft");
        verify(mapper, times(1)).selectList(any());

        clock.now = clock.now.plusSeconds(31);
        config.get("n");
        verify(mapper, times(2)).selectList(any());
    }

    @Test
    void sysConfigKeepsOldSnapshotWhenDbFails() {
        SysConfigMapper mapper = mock(SysConfigMapper.class);
        when(mapper.selectList(any())).thenReturn(List.of(cfg("a", "1"))).thenThrow(new RuntimeException("db down"));
        MutableClock clock = new MutableClock();
        DbSysConfig config = new DbSysConfig(mapper, clock);
        assertThat(config.get("a")).contains("1");
        clock.now = clock.now.plusSeconds(31);
        assertThat(config.get("a")).contains("1");
    }

    @Test
    void featureFlags() {
        FeatureFlagMapper mapper = mock(FeatureFlagMapper.class);
        when(mapper.selectList(any()))
                .thenReturn(List.of(
                        flag("on.all", true, null),
                        flag("off", false, null),
                        flag("users", true, "{\"userIds\":[7]}"),
                        flag("dev.only", true, "{\"envs\":[\"dev\"]}"),
                        flag("broken", true, "{not json")));
        DbFeatureFlags flags = new DbFeatureFlags(mapper, JsonMapper.builder().build(), "prod", new MutableClock());

        assertThat(flags.isOn("on.all")).isTrue();
        assertThat(flags.isOn("off")).isFalse();
        assertThat(flags.isOn("unknown")).isFalse();
        assertThat(flags.isOn("users", FlagContext.ofUser(7))).isTrue();
        assertThat(flags.isOn("users", FlagContext.ofUser(8))).isFalse();
        assertThat(flags.isOn("dev.only")).isFalse();
        assertThat(flags.isOn("broken")).isFalse();
    }
}
