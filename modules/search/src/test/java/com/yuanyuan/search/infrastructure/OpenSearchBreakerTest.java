package com.yuanyuan.search.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.search.infrastructure.OpenSearchClient.OpenSearchUnavailableException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class OpenSearchBreakerTest {

    final OpenSearchBreaker breaker = new OpenSearchBreaker(Duration.ofMinutes(1), 50f, 4, Duration.ofMillis(50));

    private void fail() {
        assertThatThrownBy(() -> breaker.call(() -> {
                    throw new OpenSearchUnavailableException("down");
                }))
                .isInstanceOf(OpenSearchUnavailableException.class);
    }

    @Test
    void opensAtFiftyPercentFailuresAndFailsFast() {
        assertThat(breaker.state()).isEqualTo("CLOSED");
        assertThat(breaker.<Integer>call(() -> 1)).isEqualTo(1);
        assertThat(breaker.<Integer>call(() -> 1)).isEqualTo(1);
        fail();
        fail();
        assertThat(breaker.state()).isEqualTo("OPEN");
        assertThat(breaker.stateCode()).isEqualTo(2);
        AtomicInteger calls = new AtomicInteger();
        assertThatThrownBy(() -> breaker.call(calls::incrementAndGet))
                .isInstanceOf(OpenSearchUnavailableException.class)
                .hasMessageContaining("circuit open");
        assertThat(calls).hasValue(0);
    }

    @Test
    void otherExceptionsAreNotCountedAsOutage() {
        for (int i = 0; i < 6; i++) {
            assertThatThrownBy(() -> breaker.call(() -> {
                        throw new IllegalStateException("bad query");
                    }))
                    .isInstanceOf(IllegalStateException.class);
        }
        assertThat(breaker.state()).isEqualTo("CLOSED");
    }

    @Test
    void recoversThroughHalfOpen() throws Exception {
        for (int i = 0; i < 4; i++) {
            fail();
        }
        assertThat(breaker.state()).isEqualTo("OPEN");
        Thread.sleep(80);
        for (int i = 0; i < 3; i++) {
            assertThat(breaker.<Integer>call(() -> 1)).isEqualTo(1);
        }
        assertThat(breaker.state()).isEqualTo("CLOSED");
        breaker.reset();
        assertThat(breaker.stateCode()).isZero();
    }
}
