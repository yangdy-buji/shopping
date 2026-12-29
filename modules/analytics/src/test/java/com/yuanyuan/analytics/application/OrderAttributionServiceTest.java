package com.yuanyuan.analytics.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.analytics.infrastructure.AnalyticsRepository;
import com.yuanyuan.analytics.infrastructure.AnalyticsRepository.AttributionRow;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.trade.api.OrderAttributionQueryApi;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class OrderAttributionServiceTest {

    static final Instant PAID = Instant.parse("2026-11-20T18:00:00Z");

    AnalyticsRepository repo = mock(AnalyticsRepository.class);
    OrderAttributionQueryApi orders = mock(OrderAttributionQueryApi.class);
    ConsumedEventGuard guard = mock(ConsumedEventGuard.class);
    FeatureFlags flags = mock(FeatureFlags.class);
    SysConfig config = mock(SysConfig.class);
    AtomicLong seq = new AtomicLong(100);
    IdGenerator ids = seq::incrementAndGet;
    OrderAttributionService service;

    @BeforeEach
    void setUp() {
        when(config.getDuration(eq("analytics.attribution.window"), any())).thenReturn(Duration.ofDays(30));
        service = new OrderAttributionService(
                repo, orders, guard, flags, config, ids, Clock.fixed(PAID.plusSeconds(5), ZoneOffset.UTC));
    }

    static OrderPaid paid(String eventId, String item, String discount) {
        return new OrderPaid(
                eventId,
                "S1001",
                PAID,
                "P1001",
                1,
                42L,
                1L,
                FulfillmentType.PHYSICAL,
                "PAY1",
                "ch_1",
                Money.usd("50.00"),
                PAID,
                List.of(),
                List.of(),
                Money.usd(item),
                Money.usd(discount),
                Money.usd("5.95"),
                Money.usd("3.00"),
                Money.usd("0.00"),
                false,
                true,
                true,
                1,
                false,
                CooperationMode.SELF,
                "self.vsmall.2c");
    }

    @Test
    void flagOffConsumesWithoutWriting() {
        when(flags.isOn("analytics.attribution")).thenReturn(false);
        service.on(paid("e1", "45.00", "5.00"));
        verifyNoInteractions(guard, repo, orders);
    }

    @Test
    void replayedEventIdIsSkippedByTheGuard() {
        when(flags.isOn("analytics.attribution")).thenReturn(true);
        when(guard.firstTime("e1", "analytics.attribution")).thenReturn(false);
        service.on(paid("e1", "45.00", "5.00"));
        verifyNoInteractions(repo, orders);
    }

    @Test
    void orderAlreadyAttributedIsSkipped() {
        when(flags.isOn("analytics.attribution")).thenReturn(true);
        when(guard.firstTime("e2", "analytics.attribution")).thenReturn(true);
        when(repo.attributed("S1001")).thenReturn(true);
        service.on(paid("e2", "45.00", "5.00"));
        verify(repo, never()).insertOrderAnon(anyString(), any(), anyLong(), anyString(), any(), any());
        verify(repo, never()).insertAttribution(any(), any());
    }

    @Test
    void noTouchesWritesThreeDirectRowsWithNetRevenue() {
        when(flags.isOn("analytics.attribution")).thenReturn(true);
        when(guard.firstTime("e3", "analytics.attribution")).thenReturn(true);
        when(orders.anonIdOf("S1001")).thenReturn(Optional.of("bad id")); // 格式不合格按没有
        when(repo.touchpointsFor(eq(null), eq(42L), any(), any(), anyInt())).thenReturn(List.of());
        service.on(paid("e3", "45.00", "5.00"));
        verify(repo).insertOrderAnon(eq("S1001"), eq(null), eq(42L), eq("self.vsmall.2c"), any(), any());
        ArgumentCaptor<AttributionRow> rows = ArgumentCaptor.forClass(AttributionRow.class);
        verify(repo, times(3)).insertAttribution(rows.capture(), any());
        assertThat(rows.getAllValues()).allSatisfy(r -> {
            assertThat(r.touchpointId()).isNull();
            assertThat(r.source()).isEqualTo("direct");
            assertThat(r.revenue()).isEqualByComparingTo("40.00");
            assertThat(r.bizCode()).isEqualTo("self.vsmall.2c");
        });
    }

    @Test
    void revenueNeverNegative() {
        assertThat(OrderAttributionService.revenue(paid("e", "5.00", "9.00"))).isEqualTo(Money.zero());
    }
}
