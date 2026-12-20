package com.yuanyuan.config.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.cache.InProcessCacheInvalidation;
import com.yuanyuan.common.cache.LocalCacheInvalidation;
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
    /** 多实例（review 2026-12-19 P-04）：一个实例保存后广播，其他实例收到即失效快照，不等 30 秒。 */
    @Test
    void sysConfigSavedOnOneInstanceReloadsOnTheOthers() {
        InProcessCacheInvalidation bus = new InProcessCacheInvalidation();
        SysConfigMapper mapper = mock(SysConfigMapper.class);
        when(mapper.selectList(any())).thenReturn(List.of(cfg("a", "1")), List.of(cfg("a", "2")));
        SysConfigMapper otherMapper = mock(SysConfigMapper.class);
        when(otherMapper.selectList(any())).thenReturn(List.of(cfg("a", "1")), List.of(cfg("a", "2")));
        MutableClock clock = new MutableClock();
        DbSysConfig saving = new DbSysConfig(mapper, clock, bus);
        DbSysConfig other = new DbSysConfig(otherMapper, clock, bus);
        assertThat(saving.get("a")).contains("1");
        assertThat(other.get("a")).contains("1");

        saving.invalidateEverywhere();

        // TTL 没到，两个实例都已重载
        assertThat(saving.get("a")).contains("2");
        assertThat(other.get("a")).contains("2");
        verify(otherMapper, times(2)).selectList(any());
    }

    @Test
    void sysConfigLocalInvalidateDoesNotBroadcast() {
        InProcessCacheInvalidation bus = new InProcessCacheInvalidation();
        SysConfigMapper mapper = mock(SysConfigMapper.class);
        when(mapper.selectList(any())).thenReturn(List.of(cfg("a", "1")));
        SysConfigMapper otherMapper = mock(SysConfigMapper.class);
        when(otherMapper.selectList(any())).thenReturn(List.of(cfg("a", "1")));
        MutableClock clock = new MutableClock();
        DbSysConfig local = new DbSysConfig(mapper, clock, bus);
        DbSysConfig other = new DbSysConfig(otherMapper, clock, bus);
        local.get("a");
        other.get("a");

        local.invalidate();
        local.get("a");
        other.get("a");

        verify(mapper, times(2)).selectList(any());
        verify(otherMapper, times(1)).selectList(any());
    }

    @Test
    void sysConfigBroadcastCarriesNoContent() {
        LocalCacheInvalidation bus = mock(LocalCacheInvalidation.class);
        DbSysConfig config = new DbSysConfig(mock(SysConfigMapper.class), new MutableClock(), bus);
        verify(bus).subscribe(org.mockito.ArgumentMatchers.eq(DbSysConfig.TOPIC), any());

        config.invalidateEverywhere();

        verify(bus).broadcast(DbSysConfig.TOPIC, RefreshingSnapshot.INVALIDATE_ALL);
    }

    @Test
    void featureFlagSavedOnOneInstanceReloadsOnTheOthers() {
        InProcessCacheInvalidation bus = new InProcessCacheInvalidation();
        JsonMapper json = JsonMapper.builder().build();
        FeatureFlagMapper mapper = mock(FeatureFlagMapper.class);
        when(mapper.selectList(any())).thenReturn(List.of(flag("chat.ai", true, null)));
        FeatureFlagMapper otherMapper = mock(FeatureFlagMapper.class);
        when(otherMapper.selectList(any()))
                .thenReturn(List.of(flag("chat.ai", true, null)), List.of(flag("chat.ai", false, null)));
        MutableClock clock = new MutableClock();
        DbFeatureFlags saving = new DbFeatureFlags(mapper, json, "prod", clock, bus);
        DbFeatureFlags other = new DbFeatureFlags(otherMapper, json, "prod", clock, bus);
        assertThat(other.isOn("chat.ai")).isTrue();

        // 后台在另一个实例上关掉开关
        saving.invalidateEverywhere();

        assertThat(other.isOn("chat.ai")).isFalse();
        verify(otherMapper, times(2)).selectList(any());
    }

    /** 两类快照各用各的主题，互不触发重载。 */
    @Test
    void sysConfigAndFeatureFlagTopicsAreSeparate() {
        InProcessCacheInvalidation bus = new InProcessCacheInvalidation();
        SysConfigMapper configMapper = mock(SysConfigMapper.class);
        when(configMapper.selectList(any())).thenReturn(List.of(cfg("a", "1")));
        FeatureFlagMapper flagMapper = mock(FeatureFlagMapper.class);
        when(flagMapper.selectList(any())).thenReturn(List.of(flag("f", true, null)));
        MutableClock clock = new MutableClock();
        DbSysConfig config = new DbSysConfig(configMapper, clock, bus);
        DbFeatureFlags flags =
                new DbFeatureFlags(flagMapper, JsonMapper.builder().build(), "prod", clock, bus);
        config.get("a");
        flags.isOn("f");

        flags.invalidateEverywhere();
        config.get("a");
        flags.isOn("f");

        verify(configMapper, times(1)).selectList(any());
        verify(flagMapper, times(2)).selectList(any());
    }
}
