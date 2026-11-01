package com.yuanyuan.app.id;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** 发号安全规则：没有租约不发号；续约持续失败超过安全窗口后停止发号；数据库暂时不可达时继续重试。 */
class LeasedIdGeneratorTest {

    final WorkerIdLease lease = mock(WorkerIdLease.class);
    final AtomicLong clock = new AtomicLong();
    final LeasedIdGenerator generator = new LeasedIdGenerator(
            lease, Duration.ofMinutes(1).toNanos(), Duration.ofMinutes(9).toNanos(), clock::get);

    @Test
    void refusesBeforeLeaseIsAcquired() {
        assertThatThrownBy(generator::nextId).hasMessageContaining("not started");
    }

    @Test
    void mapsWorkerIdToWorkerAndDatacenterBits() {
        when(lease.acquire()).thenReturn(Optional.of(1023));
        generator.acquire();
        long id = generator.nextId();
        // Sequence 布局：41 位时间 | 5 位 datacenter | 5 位 worker | 12 位序号
        assertThat((id >> 17) & 31).isEqualTo(31);
        assertThat((id >> 12) & 31).isEqualTo(31);
    }

    @Test
    void keepsIssuingWhileDatabaseIsBrieflyUnreachable() {
        when(lease.acquire()).thenReturn(Optional.of(7));
        generator.acquire();
        when(lease.renew(7)).thenThrow(new IllegalStateException("db down"));

        clock.addAndGet(Duration.ofMinutes(5).toNanos());
        generator.renew();

        assertThat(generator.nextId()).isPositive();
        assertThat(generator.health().getStatus().getCode()).isEqualTo("UP");
    }

    @Test
    void stopsIssuingAfterSafetyWindowWithoutSuccessfulRenewal() {
        when(lease.acquire()).thenReturn(Optional.of(7));
        generator.acquire();
        when(lease.renew(7)).thenThrow(new IllegalStateException("db down"));

        clock.addAndGet(Duration.ofMinutes(9).plusSeconds(1).toNanos());
        generator.renew();

        assertThatThrownBy(generator::nextId).hasMessageContaining("safety window");
        assertThat(generator.health().getStatus().getCode()).isEqualTo("DOWN");
    }

    @Test
    void successfulRenewalResetsTheWindow() {
        when(lease.acquire()).thenReturn(Optional.of(7));
        when(lease.renew(7)).thenReturn(true);
        generator.acquire();

        clock.addAndGet(Duration.ofMinutes(8).toNanos());
        generator.renew();
        clock.addAndGet(Duration.ofMinutes(8).toNanos());

        assertThat(generator.nextId()).isPositive();
    }
}
