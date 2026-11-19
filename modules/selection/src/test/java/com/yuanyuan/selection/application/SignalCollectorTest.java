package com.yuanyuan.selection.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.selection.application.TrendSourceCatalog.Source;
import com.yuanyuan.selection.infrastructure.SelectionRepository;
import com.yuanyuan.selection.infrastructure.SelectionRepository.ConfigRow;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.trend.ComplianceClass;
import com.yuanyuan.spi.trend.DiscoverPort;
import com.yuanyuan.spi.trend.MetricType;
import com.yuanyuan.spi.trend.Page;
import com.yuanyuan.spi.trend.QuotaModel;
import com.yuanyuan.spi.trend.SignalKind;
import com.yuanyuan.spi.trend.SourceCapability;
import com.yuanyuan.spi.trend.TrendSignal;
import com.yuanyuan.spi.trend.TrendSourceProfile;
import com.yuanyuan.spi.trend.TrendSourceProvider;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

/** 采集编排的单测（平台 SPI 计划 X1）：一个来源失败按契约分类记 FAILED、其余照常；分页在声明的上限停下；总开关关闭什么都不做。 */
class SignalCollectorTest {

    static final LocalDate DAY = LocalDate.of(2026, 11, 19);

    final TrendSourceCatalog catalog = mock(TrendSourceCatalog.class);
    final SourceConfigService configs = mock(SourceConfigService.class);
    final SelectionRepository repo = mock(SelectionRepository.class);
    final SignalWriter writer = mock(SignalWriter.class);
    final SelectionSettings settings = mock(SelectionSettings.class);
    final IdGenerator ids = mock(IdGenerator.class);
    final TransactionTemplate tx = new TransactionTemplate() {
        @Override
        public <T> T execute(TransactionCallback<T> action) {
            return action.doInTransaction(mock(TransactionStatus.class));
        }
    };
    final SignalCollector collector = new SignalCollector(catalog, configs, repo, writer, settings, ids, tx);

    SignalCollectorTest() {
        when(settings.enabled()).thenReturn(true);
        when(settings.websearchEnabled()).thenReturn(true);
        when(settings.retentionDays()).thenReturn(90);
        when(settings.verifyMaxKeywords()).thenReturn(10);
        when(settings.clock()).thenReturn(Clock.fixed(Instant.parse("2026-11-19T11:10:00Z"), ZoneOffset.UTC));
        when(writer.write(anyString(), any(), any(), anyLong(), any()))
                .thenAnswer(inv -> ((List<?>) inv.getArgument(2)).size());
    }

    @Test
    void oneFailingSourceDoesNotStopTheOthers() {
        Source bad = source(
                "bad",
                (ctx, q, c) -> {
                    throw SpiException.rateLimited("429", Duration.ofSeconds(5));
                },
                5);
        Source good = source("good", (ctx, q, c) -> Page.last(List.of(signal("k1"), signal("k2"))), 5);
        wire(bad, good);
        List<SignalCollector.Outcome> out = collector.collect(DAY);
        assertThat(out)
                .extracting(
                        SignalCollector.Outcome::sourceCode,
                        SignalCollector.Outcome::status,
                        SignalCollector.Outcome::errorKind)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("bad", "FAILED", "RATE_LIMITED"),
                        org.assertj.core.groups.Tuple.tuple("good", "SUCCEEDED", null));
        assertThat(out.get(1).signalCount()).isEqualTo(2);
        verify(writer, never()).write(eq("bad"), any(), any(), anyLong(), any());
        verify(repo)
                .upsertRun(
                        anyLong(),
                        eq(DAY),
                        eq("bad"),
                        eq("DISCOVER"),
                        eq("FAILED"),
                        eq(0),
                        eq("RATE_LIMITED"),
                        anyString(),
                        any(),
                        any());
    }

    @Test
    void paginationStopsAtTheDeclaredLimit() {
        AtomicInteger pages = new AtomicInteger();
        Source endless = source(
                "endless",
                (ctx, q, c) -> {
                    int n = pages.incrementAndGet();
                    return new Page<>(List.of(signal("p" + n)), Optional.of(String.valueOf(n)));
                },
                3);
        wire(endless);
        List<SignalCollector.Outcome> out = collector.collect(DAY);
        assertThat(pages.get()).isEqualTo(3);
        assertThat(out.getFirst().signalCount()).isEqualTo(3);
    }

    @Test
    void flagOffDoesNothing() {
        when(settings.enabled()).thenReturn(false);
        assertThat(collector.collect(DAY)).isEmpty();
        verify(configs, never()).ensureConfigs();
    }

    private void wire(Source... sources) {
        when(configs.ensureConfigs()).thenReturn(List.of(sources));
        when(repo.configs())
                .thenReturn(java.util.Arrays.stream(sources)
                        .map(s -> new ConfigRow(
                                s.code(),
                                true,
                                "DAILY",
                                null,
                                "OFFICIAL_API",
                                null,
                                null,
                                null,
                                null,
                                BigDecimal.ONE,
                                null,
                                null,
                                null,
                                0))
                        .toList());
        when(repo.topSubjects(any(), anyInt())).thenReturn(List.of());
        when(catalog.call(any(), any(), any(), any())).thenAnswer(inv -> {
            Source s = inv.getArgument(0);
            java.util.function.BiFunction<TrendSourceProvider, com.yuanyuan.spi.CallContext, ?> fn = inv.getArgument(3);
            return fn.apply(
                    s.provider(),
                    com.yuanyuan.selection.application.sources.PlatformContexts.of(
                            s.code(), java.util.Map.of(), com.yuanyuan.spi.CallBudget.unlimited(), Clock.systemUTC()));
        });
    }

    static Source source(String code, DiscoverPort port, int maxPages) {
        TrendSourceProfile profile = new TrendSourceProfile(
                EnumSet.of(SourceCapability.DISCOVER),
                Set.of(SignalKind.KEYWORD),
                Set.of(MetricType.COUNT),
                Set.of("US"),
                ComplianceClass.OFFICIAL_API,
                Duration.ofDays(1),
                new QuotaModel(1, 0, 10, maxPages),
                Duration.ofDays(90),
                false);
        TrendSourceProvider p = mock(TrendSourceProvider.class);
        when(p.discover()).thenReturn(Optional.of(port));
        when(p.profile()).thenReturn(profile);
        return new Source(code, code, true, profile, profile.capabilityNames(), p);
    }

    static TrendSignal signal(String key) {
        Instant now = Instant.parse("2026-11-19T08:00:00Z");
        return new TrendSignal(
                "",
                key,
                SignalKind.KEYWORD,
                key,
                Optional.empty(),
                Optional.empty(),
                MetricType.COUNT,
                1,
                Optional.empty(),
                List.of(),
                "US",
                now,
                com.yuanyuan.spi.trend.Window.ending(now, Duration.ofDays(7)));
    }
}
