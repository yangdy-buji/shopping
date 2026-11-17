package com.yuanyuan.spi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.spi.ConnectionRef.Environment;
import com.yuanyuan.spi.HealthStatus.State;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DescriptorAndHealthTest {

    private static final Instant NOW = Instant.parse("2026-11-16T08:00:00Z");

    @SpiContract(capability = "demo", version = "1.0")
    interface DemoProvider extends CapabilityProvider {}

    @Test
    void contractAnnotationIsVisibleAtRuntime() {
        SpiContract c = DemoProvider.class.getAnnotation(SpiContract.class);
        assertThat(c.capability()).isEqualTo("demo");
        assertThat(c.version()).isEqualTo("1.0");
    }

    @Test
    void descriptorValidatesCodeAndVersion() {
        ProviderDescriptor d = new ProviderDescriptor("1688", "1688", "2.1", Set.of("CATALOG_SEARCH"));
        assertThat(d.declares("CATALOG_SEARCH")).isTrue();
        assertThat(d.declares("SANDBOX")).isFalse();
        assertThat(d.contractMajor()).isEqualTo(2);
        assertThat(new ProviderDescriptor("cj", "CJ", "1.0", null).capabilities())
                .isEmpty();
        assertThatThrownBy(() -> new ProviderDescriptor("cj", null, "1.0", Set.of()))
                .isInstanceOf(NullPointerException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"CJ", "c.j", "-cj", "cj-", ""})
    void descriptorRejectsBadCodes(String code) {
        assertThatThrownBy(() -> new ProviderDescriptor(code, "x", "1.0", Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "v1.0", "1.0.0", "1."})
    void descriptorRejectsBadVersions(String version) {
        assertThatThrownBy(() -> new ProviderDescriptor("cj", "x", version, Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void descriptorRejectsNullCodeAndVersion() {
        assertThatThrownBy(() -> new ProviderDescriptor(null, "x", "1.0", Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProviderDescriptor("x".repeat(33), "x", "1.0", Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProviderDescriptor("cj", "x", null, Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void healthFactories() {
        assertThat(HealthStatus.up(NOW).isUp()).isTrue();
        assertThat(HealthStatus.up(NOW).detail()).isEmpty();
        HealthStatus degraded = HealthStatus.degraded("quota 90%", NOW);
        assertThat(degraded.state()).isEqualTo(State.DEGRADED);
        assertThat(degraded.isUp()).isFalse();
        assertThat(HealthStatus.down("token expired", NOW).state()).isEqualTo(State.DOWN);
        assertThat(new HealthStatus(State.DOWN, null, NOW).detail()).isEmpty();
        assertThatThrownBy(() -> new HealthStatus(null, "", NOW)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void connectionRef() {
        assertThat(new ConnectionRef("c1", "acct", Environment.LIVE).isLive()).isTrue();
        assertThat(new ConnectionRef("c1", null, Environment.SANDBOX).accountRef())
                .isEmpty();
        assertThatThrownBy(() -> new ConnectionRef(" ", "a", Environment.LIVE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ConnectionRef(null, "a", Environment.LIVE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ConnectionRef("c1", "a", null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void deadline() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        Deadline d = Deadline.after(clock, Duration.ofSeconds(2));
        assertThat(d.at()).isEqualTo(NOW.plusSeconds(2));
        assertThat(d.remaining(clock)).isEqualTo(Duration.ofSeconds(2));
        assertThat(d.isExpired(clock)).isFalse();
        Deadline past = Deadline.at(NOW.minusSeconds(1));
        assertThat(past.remaining(clock)).isEqualTo(Duration.ZERO);
        assertThat(past.isExpired(clock)).isTrue();
        assertThatThrownBy(() -> Deadline.after(clock, Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Deadline.at(null)).isInstanceOf(NullPointerException.class);
    }
}
