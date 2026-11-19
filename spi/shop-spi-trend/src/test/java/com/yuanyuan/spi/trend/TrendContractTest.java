package com.yuanyuan.spi.trend;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiContract;
import com.yuanyuan.spi.SpiException;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TrendContractTest {

    static final Instant NOW = Instant.parse("2026-11-19T11:00:00Z");
    static final Window WEEK = Window.ending(NOW, Duration.ofDays(7));

    @Test
    void contractAnnotation() {
        SpiContract spec = TrendSourceProvider.class.getAnnotation(SpiContract.class);
        assertThat(spec.capability()).isEqualTo("trend");
        assertThat(spec.version()).isEqualTo("1.0");
    }

    @Test
    void evidenceRequiresHttpsAndHidesExcerpt() {
        assertThatThrownBy(() -> new Evidence("http://a.example/x", "", "", ""))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Evidence("not a uri", "", "", "")).isInstanceOf(IllegalArgumentException.class);
        Evidence e = new Evidence("https://a.example/x", "t", "p", "secret-excerpt" + "x".repeat(400));
        assertThat(e.excerpt()).hasSize(Evidence.MAX_EXCERPT);
        assertThat(e.toString()).doesNotContain("secret-excerpt");
    }

    @Test
    void signalValidatesAndHidesEvidence() {
        TrendSignal s = signal("k1", "neck fan");
        assertThat(s.toString()).doesNotContain("excerpt-marker");
        assertThatThrownBy(() -> signal(" ", "x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> signal("k", " ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TrendSignal(
                        "",
                        "k",
                        SignalKind.KEYWORD,
                        "x",
                        null,
                        null,
                        MetricType.COUNT,
                        Double.NaN,
                        null,
                        null,
                        "US",
                        NOW,
                        WEEK))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void queriesAndWindow() {
        assertThat(new VerifyQuery(List.of(" a ", "a", "", "b"), "US", WEEK).keywords())
                .containsExactly("a", "b");
        assertThatThrownBy(() -> new VerifyQuery(List.of(" "), "US", WEEK))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Window(NOW, NOW)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DiscoverQuery("US", WEEK, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new Page<>(List.of(1), Optional.of(" ")).nextCursor()).isEmpty();
        assertThat(new InboundPayload("text/csv", "kw,https://x", NOW).toString())
                .doesNotContain("kw");
    }

    @Test
    void textGuards() {
        assertThat(TextGuards.looksLikePii("mail me at a.b@example.com")).isTrue();
        assertThat(TextGuards.looksLikePii("call (415) 555-0100 now")).isTrue();
        assertThat(TextGuards.looksLikePii("Top 10 neck fans of 2026, 3,500 reviews"))
                .isFalse();
        assertThat(TextGuards.dropIfPii("x@y.io")).isEmpty();
    }

    @Test
    void validatorChecksPortsAndCompliance() {
        assertThat(TrendProfileValidator.violations(
                        new Fake(EnumSet.of(SourceCapability.DISCOVER), ComplianceClass.OFFICIAL_API, true)))
                .isEmpty();
        assertThat(TrendProfileValidator.violations(
                        new Fake(EnumSet.of(SourceCapability.VERIFY), ComplianceClass.OFFICIAL_API, true)))
                .anyMatch(v -> v.contains("VERIFY is declared"))
                .anyMatch(v -> v.contains("discover() is provided"));
        assertThat(TrendProfileValidator.violations(
                        new Fake(EnumSet.of(SourceCapability.DISCOVER), ComplianceClass.OPERATOR_IMPORT, true)))
                .anyMatch(v -> v.contains("OPERATOR_IMPORT"));
        assertThatThrownBy(() -> TrendProfileValidator.validate(
                        new Fake(EnumSet.of(SourceCapability.DISCOVER), ComplianceClass.OFFICIAL_API, false)))
                .isInstanceOf(SpiException.class)
                .satisfies(
                        e -> assertThat(((SpiException) e).reasonCode()).contains(TrendReasons.PROFILE_INCONSISTENT));
        assertThat(ComplianceClass.OPERATOR_IMPORT.schedulable()).isFalse();
    }

    static TrendSignal signal(String key, String subject) {
        return new TrendSignal(
                "",
                key,
                SignalKind.KEYWORD,
                subject,
                Optional.empty(),
                Optional.empty(),
                MetricType.MENTIONS,
                3,
                Optional.empty(),
                List.of(new Evidence("https://news.example/a", "t", "p", "excerpt-marker")),
                "US",
                NOW,
                WEEK);
    }

    record Fake(Set<SourceCapability> caps, ComplianceClass compliance, boolean withDiscover)
            implements TrendSourceProvider {
        @Override
        public ProviderDescriptor descriptor() {
            return new ProviderDescriptor(
                    "fake", "Fake", "1.0", caps.stream().map(Enum::name).collect(java.util.stream.Collectors.toSet()));
        }

        @Override
        public HealthStatus health(CallContext ctx) {
            return HealthStatus.up(NOW);
        }

        @Override
        public TrendSourceProfile profile() {
            return new TrendSourceProfile(
                    caps,
                    Set.of(SignalKind.KEYWORD),
                    Set.of(MetricType.MENTIONS),
                    Set.of("US"),
                    compliance,
                    Duration.ofDays(1),
                    QuotaModel.unmetered(),
                    Duration.ofDays(90),
                    false);
        }

        @Override
        public Optional<DiscoverPort> discover() {
            return withDiscover ? Optional.of((ctx, q, c) -> Page.last(List.of())) : Optional.empty();
        }
    }
}
