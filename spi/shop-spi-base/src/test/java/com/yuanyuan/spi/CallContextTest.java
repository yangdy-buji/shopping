package com.yuanyuan.spi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.ConnectionRef.Environment;
import com.yuanyuan.spi.SpiException.Kind;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class CallContextTest {

    private static final Instant NOW = Instant.parse("2026-11-16T08:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private static final CredentialAccessor CREDS =
            name -> "api-key".equals(name) ? Optional.of("secret") : Optional.empty();

    private static final TokenCache TOKENS = new TokenCache() {
        private final AtomicReference<Token> cached = new AtomicReference<>();

        @Override
        public String get(String key, Supplier<Token> loader) {
            Token t = cached.get();
            if (t == null || t.isExpired(CLOCK.instant())) {
                t = loader.get();
                cached.set(t);
            }
            return t.value();
        }

        @Override
        public void invalidate(String key) {
            cached.set(null);
        }
    };

    private static CallContext context(Deadline deadline, Map<String, String> settings) {
        return new CallContext(
                BizContext.of("dropship.self.vsmall.2c"),
                new ConnectionRef("cj-main", "acct-1", Environment.SANDBOX),
                CREDS,
                TOKENS,
                CallBudget.unlimited(),
                settings,
                deadline,
                CLOCK);
    }

    @Test
    void settingsAreCopiedAndReadable() {
        Map<String, String> settings = new HashMap<>(Map.of("supply.priority", "1"));
        CallContext ctx = context(Deadline.after(CLOCK, Duration.ofSeconds(5)), settings);
        settings.put("other", "x");
        assertThat(ctx.setting("supply.priority")).contains("1");
        assertThat(ctx.setting("other")).isEmpty();
        assertThat(context(Deadline.at(NOW.plusSeconds(1)), null).settings()).isEmpty();
    }

    @Test
    void requiredPartsMustBePresent() {
        assertThatThrownBy(() -> new CallContext(
                        null,
                        new ConnectionRef("c", null, Environment.LIVE),
                        CREDS,
                        TOKENS,
                        CallBudget.unlimited(),
                        Map.of(),
                        Deadline.at(NOW),
                        CLOCK))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void deadlineCheckThrowsRetryableOnceExpired() {
        context(Deadline.at(NOW.plusMillis(1)), Map.of()).checkDeadline();
        assertThatThrownBy(() -> context(Deadline.at(NOW), Map.of()).checkDeadline())
                .isInstanceOfSatisfying(
                        SpiException.class, e -> assertThat(e.kind()).isEqualTo(Kind.RETRYABLE));
    }

    @Test
    void credentialsRequireRaisesAuthFailedWithoutSecret() {
        assertThat(CREDS.require("api-key")).isEqualTo("secret");
        assertThatThrownBy(() -> CREDS.require("client-secret")).isInstanceOfSatisfying(SpiException.class, e -> {
            assertThat(e.kind()).isEqualTo(Kind.AUTH_FAILED);
            assertThat(e).hasMessage("credential missing: client-secret");
        });
    }

    @Test
    void tokenToStringHidesValue() {
        TokenCache.Token token = new TokenCache.Token("tok-123", NOW.plusSeconds(60));
        assertThat(token.toString()).doesNotContain("tok-123");
        assertThat(token.isExpired(NOW)).isFalse();
        assertThat(token.isExpired(NOW.plusSeconds(60))).isTrue();
        assertThat(TOKENS.get("access-token", () -> token)).isEqualTo("tok-123");
        TOKENS.invalidate("access-token");
        assertThat(TOKENS.get("access-token", () -> new TokenCache.Token("tok-456", NOW.plusSeconds(60))))
                .isEqualTo("tok-456");
    }

    @Test
    void unlimitedBudgetAlwaysGrants() {
        CallBudget budget = CallBudget.unlimited();
        assertThat(budget.tryAcquire("product/query", 10)).isTrue();
        budget.acquire("product/query", 10);
        budget.recordCost("messages", Money.usd(new BigDecimal("0.20")));
        assertThatThrownBy(() -> budget.tryAcquire("x", -1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void acquireThrowsQuotaExhaustedWhenDenied() {
        CallBudget denied = new CallBudget() {
            @Override
            public boolean tryAcquire(String operation, long units) {
                return false;
            }

            @Override
            public void recordCost(String operation, Money cost) {}
        };
        assertThatThrownBy(() -> denied.acquire("listV2", 50))
                .isInstanceOfSatisfying(
                        SpiException.class, e -> assertThat(e.kind()).isEqualTo(Kind.QUOTA_EXHAUSTED));
    }
}
