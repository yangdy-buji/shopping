package com.yuanyuan.b2b.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.yuanyuan.b2b.infrastructure.PublishRequestRepository;
import com.yuanyuan.b2b.infrastructure.PublishRunRepository;
import com.yuanyuan.b2b.infrastructure.PublishRunRepository.RunRow;
import com.yuanyuan.b2b.infrastructure.SiteBuildInfoClient;
import com.yuanyuan.channel.open.api.SiteDeployApi;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;

/** 低频漂移核对（每 10 分钟）：站点 build-info 与最近写进 latest.json 的快照不一致、又没有进行中的发布 → 告警一次，不改任何状态。 */
class SiteDriftTest {

    static final String V1 = "20261124T150000Z-aaaaaaaa";
    static final String V2 = "20261124T160000Z-bbbbbbbb";

    final MutableClock clock = new MutableClock(Instant.parse("2026-11-24T18:00:00Z"));
    final PublishRunRepository runs = mock(PublishRunRepository.class);
    final SiteBuildInfoClient site = mock(SiteBuildInfoClient.class);
    final PublishAvailability availability = mock(PublishAvailability.class);
    final SiteDeployApi deploy = mock(SiteDeployApi.class);
    final SiteLiveChecker checker = new SiteLiveChecker(
            runs,
            mock(PublishRequestRepository.class),
            mock(SiteBlockGuard.class),
            site,
            deploy,
            availability,
            mock(B2bSettings.class),
            clock,
            mock(PlatformTransactionManager.class));

    final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    final Logger logger = (Logger) LoggerFactory.getLogger("com.yuanyuan.b2b");

    @BeforeEach
    void setUp() {
        appender.start();
        logger.addAppender(appender);
        when(availability.available()).thenReturn(true);
        when(runs.waitingLive()).thenReturn(List.of());
        when(runs.current()).thenReturn(Optional.empty());
        written(V2, "LIVE");
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(appender);
    }

    @Test
    void alertsOncePerDrift() {
        live(V1);
        checker.runOnce();
        assertThat(alerts()).hasSize(1);
        assertThat(alerts().getFirst().getLevel()).isEqualTo(Level.ERROR);
        assertThat(alerts().getFirst().getFormattedMessage()).contains(V2).contains(V1);
        for (int i = 0; i < 6; i++) {
            clock.advance(Duration.ofMinutes(11));
            checker.runOnce();
        }
        assertThat(alerts()).as("同一次漂移只告警一次").hasSize(1);
        // 恢复一致之后再漂移，算新的一次
        live(V2);
        clock.advance(Duration.ofMinutes(11));
        checker.runOnce();
        live(V1);
        clock.advance(Duration.ofMinutes(11));
        checker.runOnce();
        assertThat(alerts()).hasSize(2);
        noStateChange();
    }

    /** 没恢复一致之前，线上版本或应有版本又变了仍算同一次漂移，不再告警。 */
    @Test
    void alertsOnceUntilTheSiteMatches() {
        live(V1);
        checker.runOnce();
        live("20260101T000000Z-00000000");
        clock.advance(Duration.ofMinutes(11));
        checker.runOnce();
        written("20261124T170000Z-cccccccc", "LIVE");
        clock.advance(Duration.ofMinutes(11));
        checker.runOnce();
        assertThat(alerts()).hasSize(1);
    }

    @Test
    void checksEveryTenMinutes() {
        live(V2);
        for (int i = 0; i < 20; i++) {
            checker.runOnce();
            clock.advance(Duration.ofMinutes(1));
        }
        verify(site, times(2)).catalogVersion();
        assertThat(alerts()).isEmpty();
    }

    @Test
    void notWhileARunIsInProgress() {
        live(V1);
        RunRow building = row(V2, "BUILDING");
        when(runs.current()).thenReturn(Optional.of(building));
        checker.runOnce();
        assertThat(alerts()).isEmpty();
        verify(site, never()).catalogVersion();
    }

    /** 读站点期间开始了新的发布：下一轮再看。 */
    @Test
    void notWhenARunStartsDuringTheProbe() {
        live(V1);
        RunRow building = row(V2, "BUILDING");
        when(runs.current()).thenReturn(Optional.empty(), Optional.of(building));
        checker.runOnce();
        assertThat(alerts()).isEmpty();
    }

    /** 刚结束的发布：站点边缘还可能短暂返回旧文件。 */
    @Test
    void notRightAfterARunFinished() {
        live(V1);
        RunRow justNow = row(V2, "LIVE", now().minusMinutes(3));
        when(runs.latestWritten()).thenReturn(Optional.of(justNow));
        checker.runOnce();
        assertThat(alerts()).isEmpty();
        verify(site, never()).catalogVersion();
    }

    @Test
    void notWhenNeverPublishedOrUnavailable() {
        live(V1);
        when(runs.latestWritten()).thenReturn(Optional.empty());
        checker.runOnce();
        written(V2, "LIVE");
        when(availability.available()).thenReturn(false);
        clock.advance(Duration.ofMinutes(11));
        checker.runOnce();
        assertThat(alerts()).isEmpty();
        verify(site, never()).catalogVersion();
    }

    /** 读不到站点不是漂移（等待上线的由时限兜底）。 */
    @Test
    void unreadableBuildInfoIsNotADrift() {
        when(site.catalogVersion()).thenReturn(Optional.empty());
        checker.runOnce();
        assertThat(alerts()).isEmpty();
    }

    // ---------------------------------------------------------------- 辅助

    private void live(String version) {
        when(site.catalogVersion()).thenReturn(Optional.of(version));
    }

    private void written(String version, String status) {
        RunRow r = row(version, status);
        when(runs.latestWritten()).thenReturn(Optional.of(r));
    }

    private RunRow row(String version, String status) {
        return row(version, status, now().minusHours(2));
    }

    private RunRow row(String version, String status, LocalDateTime updatedAt) {
        return new RunRow(
                1, version, "h", status, "AUTO", null, 1L, updatedAt, updatedAt, updatedAt, null, updatedAt, 1, null,
                updatedAt, false, null, 3, updatedAt);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private List<ILoggingEvent> alerts() {
        return appender.list.stream()
                .filter(e -> e.getFormattedMessage().startsWith("B2B_SITE_DRIFT"))
                .toList();
    }

    private void noStateChange() {
        verify(runs, never()).live(anyLong(), anyInt(), any());
        verify(runs, never()).notLive(anyLong(), anyInt(), anyString(), any());
        verify(runs, never()).rehook(anyLong(), anyInt(), any());
        verify(deploy, never()).trigger(any());
    }

    static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
