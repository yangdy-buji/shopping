package com.yuanyuan.trade.application.checkout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.trade.infrastructure.OrderNoClaimMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Iterator;
import java.util.List;
import org.junit.jupiter.api.Test;

class OrderNumbersTest {

    /** 洛杉矶（缺省站点业务日时区）2026-12-26 20:00，UTC 已是 27 日。 */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-27T04:00:00Z"), ZoneOffset.UTC);

    private final OrderNoClaimMapper claims = mock(OrderNoClaimMapper.class);

    private OrderNumbers numbers(Integer... randoms) {
        Iterator<Integer> it = List.of(randoms).iterator();
        return new OrderNumbers(claims, CLOCK, bound -> it.next());
    }

    @Test
    void usesTheSiteBusinessDay() {
        when(claims.claim(anyString(), any())).thenReturn(1);
        OrderNumbers n = numbers(483_915, 7);
        assertThat(n.nextOrderNo()).isEqualTo("S261226483915");
        assertThat(n.nextParentOrderNo()).isEqualTo("P261226000007");
    }

    @Test
    void takesAnotherNumberWhenTheFirstIsTaken() {
        when(claims.claim(anyString(), any())).thenReturn(1);
        when(claims.claim(eq("S261226000001"), any())).thenReturn(0);
        assertThat(numbers(1, 2).nextOrderNo()).isEqualTo("S261226000002");
    }

    @Test
    void failsInsteadOfReusingANumber() {
        when(claims.claim(anyString(), any())).thenReturn(0);
        OrderNumbers n = new OrderNumbers(claims, CLOCK, bound -> 1);
        assertThatThrownBy(n::nextOrderNo).isInstanceOf(IllegalStateException.class);
        verify(claims, times(OrderNumbers.MAX_ATTEMPTS)).claim(anyString(), any());
    }
}
