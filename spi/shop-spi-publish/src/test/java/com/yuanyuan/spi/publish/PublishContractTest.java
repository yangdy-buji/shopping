package com.yuanyuan.spi.publish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiContract;
import com.yuanyuan.spi.SpiException;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PublishContractTest {

    static PlatformProfile pp(Platform p, boolean draft) {
        return new PlatformProfile(
                p,
                Set.of(PostFormat.IMAGE),
                2200,
                10,
                Set.of(AspectRatio.SQUARE_1_1),
                false,
                false,
                draft,
                DailyCap.of(100),
                CostModel.subscription());
    }

    static PublisherProvider provider(
            Set<PublishCapability> caps, List<PlatformProfile> platforms, boolean metricsPort) {
        PublisherProfile profile = new PublisherProfile(platforms, caps);
        return new PublisherProvider() {
            @Override
            public ProviderDescriptor descriptor() {
                return new ProviderDescriptor("x", "X", "1.0", profile.capabilityNames());
            }

            @Override
            public HealthStatus health(CallContext ctx) {
                return HealthStatus.up(Instant.EPOCH);
            }

            @Override
            public PublisherProfile profile() {
                return profile;
            }

            @Override
            public PublishOutcome publish(CallContext ctx, PublishRequest req) {
                throw SpiException.unsupported("publish");
            }

            @Override
            public PublishStatus status(CallContext ctx, ExternalPostRef ref) {
                return PublishStatus.notFound();
            }

            @Override
            public Optional<MetricsPort> metrics() {
                return metricsPort ? Optional.of((c, r) -> Optional.empty()) : Optional.empty();
            }
        };
    }

    @Test
    void contractAnnotation() {
        SpiContract spec = PublisherProvider.class.getAnnotation(SpiContract.class);
        assertThat(spec.capability()).isEqualTo("publish");
        assertThat(spec.version()).isEqualTo("1.0");
    }

    @Test
    void validatorChecksPortsPlatformsAndMultiPlatform() {
        assertThat(PublishProfileValidator.violations(provider(
                        EnumSet.of(PublishCapability.METRICS, PublishCapability.MULTI_PLATFORM),
                        List.of(pp(Platform.INSTAGRAM, false), pp(Platform.FACEBOOK, false)),
                        true)))
                .isEmpty();
        assertThat(PublishProfileValidator.violations(provider(
                        EnumSet.of(PublishCapability.METRICS),
                        List.of(pp(Platform.INSTAGRAM, false), pp(Platform.FACEBOOK, false)),
                        false)))
                .anyMatch(s -> s.contains("METRICS is declared"))
                .anyMatch(s -> s.contains("MULTI_PLATFORM"));
        assertThat(PublishProfileValidator.violations(
                        provider(EnumSet.noneOf(PublishCapability.class), List.of(pp(Platform.TIKTOK, true)), true)))
                .anyMatch(s -> s.contains("metrics() is provided"))
                .anyMatch(s -> s.contains("DRAFT_TO_INBOX"));
        assertThat(PublishProfileValidator.violations(
                        provider(EnumSet.noneOf(PublishCapability.class), List.of(), false)))
                .anyMatch(s -> s.contains("at least one platform"));
    }

    @Test
    void dailyCapHalfAndCostModel() {
        assertThat(DailyCap.of(100).half()).isEqualTo(50);
        assertThat(DailyCap.of(1).half()).isEqualTo(1);
        assertThat(DailyCap.of(0).half()).isEqualTo(Integer.MAX_VALUE);
        CostModel x = new CostModel(Money.usd("0.015"), Money.usd("0.20"));
        assertThat(x.costOf(true)).isEqualTo(Money.usd("0.20"));
        assertThat(CostModel.subscription().costOf(true)).isEqualTo(Money.usd("0.00"));
    }

    @Test
    void requestValidatesKeyAndHidesTextInToString() {
        assertThatThrownBy(() -> new PublishRequest("", Platform.X, "a", "t", List.of(), null, null, null, false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
                        new PublishRequest("k".repeat(65), Platform.X, "a", "t", List.of(), null, null, null, false))
                .isInstanceOf(IllegalArgumentException.class);
        PublishRequest r = new PublishRequest(
                "123", Platform.X, "acct", "secret text", List.of(), "https://a.example", null, null, false);
        assertThat(r.toString()).doesNotContain("secret text").doesNotContain("a.example");
        assertThatThrownBy(() -> MediaItem.image("ftp://x/y.png", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MediaItem.image("/relative.png", null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void outcomesAndStatus() {
        ExternalPostRef ref = new ExternalPostRef("p1", Platform.PINTEREST);
        assertThat(new PublishOutcome.Pending(ref, null).retryAfter()).isPositive();
        assertThat(new PublishOutcome.Rejected(PublishReasons.CONTENT_REJECTED, null).message())
                .isEmpty();
        assertThat(PublishStatus.published("https://p/1", "1").state()).isEqualTo(PublishStatus.State.PUBLISHED);
        assertThatThrownBy(() -> new ExternalPostRef(" ", Platform.X)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PostMetrics(-1, 0, 0, 0, Instant.EPOCH))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
