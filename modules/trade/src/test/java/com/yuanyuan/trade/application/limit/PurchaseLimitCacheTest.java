package com.yuanyuan.trade.application.limit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.cache.LocalCacheInvalidation;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.trade.application.limit.PurchaseLimitService.BuyerIdentity;
import com.yuanyuan.trade.application.limit.PurchaseLimitService.LimitLine;
import com.yuanyuan.trade.application.limit.PurchaseLimitService.LineVerdict;
import com.yuanyuan.trade.infrastructure.PurchaseLimitMapper;
import com.yuanyuan.trade.infrastructure.PurchaseLimitRow;
import com.yuanyuan.trade.infrastructure.TradeSqlMapper;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 限购只读校验：规则缓存与失效、同一规则覆盖多行时已购数量只查一次（变更 iteration-5 #847）。 */
class PurchaseLimitCacheTest {

    final PurchaseLimitMapper limits = mock(PurchaseLimitMapper.class);
    final TradeSqlMapper sql = mock(TradeSqlMapper.class);
    final SysConfig config = mock(SysConfig.class);
    final LocalCacheInvalidation invalidation = mock(LocalCacheInvalidation.class);
    final Instant now = Instant.parse("2026-12-08T12:00:00Z");
    PurchaseLimitService service;
    Consumer<String> onInvalidate;

    static PurchaseLimitRow globalRule() {
        PurchaseLimitRow r = new PurchaseLimitRow();
        r.id = 7L;
        r.sellerId = 1L;
        r.scopeType = "GLOBAL";
        r.perBuyerMax = new BigDecimal("5");
        r.windowType = "LIFETIME";
        r.countDimensions = "[\"ACCOUNT\"]";
        r.status = "ACTIVE";
        return r;
    }

    static LimitLine line(String key, long offerId) {
        return new LimitLine(key, null, 0, 1, offerId, offerId, 9, Quantity.of(1));
    }

    @BeforeEach
    void setUp() {
        when(config.getInt(eq(PurchaseLimitService.RULES_CACHE_KEY), anyInt())).thenReturn(30);
        when(limits.selectList(any())).thenReturn(List.of(globalRule()));
        when(sql.countedQuantity(anyLong(), any(), any(), anyString(), any())).thenReturn(new BigDecimal("2"));
        service = new PurchaseLimitService(
                limits, null, sql, null, null, null, Clock.fixed(now, ZoneOffset.UTC), config, invalidation);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Consumer<String>> handler = ArgumentCaptor.forClass(Consumer.class);
        verify(invalidation).subscribe(eq(PurchaseLimitService.RULES_TOPIC), handler.capture());
        onInvalidate = handler.getValue();
    }

    @Test
    void readOnlyChecksReuseCachedRulesUntilInvalidated() {
        BuyerIdentity who = new BuyerIdentity(42, null, null);
        service.check(who, List.of(line("a", 1)), now);
        service.check(who, List.of(line("a", 1)), now);
        verify(limits, times(1)).selectList(any());

        onInvalidate.accept("*");
        service.check(who, List.of(line("a", 1)), now);
        verify(limits, times(2)).selectList(any());
    }

    @Test
    void zeroSecondsDisablesTheCache() {
        when(config.getInt(eq(PurchaseLimitService.RULES_CACHE_KEY), anyInt())).thenReturn(0);
        BuyerIdentity who = new BuyerIdentity(42, null, null);
        service.check(who, List.of(line("a", 1)), now);
        service.check(who, List.of(line("a", 1)), now);
        verify(limits, times(2)).selectList(any());
    }

    @Test
    void oneRuleCoveringSeveralLinesCountsPurchasesOnce() {
        Map<String, LineVerdict> v = service.check(
                new BuyerIdentity(42, null, null), List.of(line("a", 1), line("b", 2), line("c", 3)), now);
        verify(sql, times(1)).countedQuantity(anyLong(), any(), any(), anyString(), any());
        // 每人 5、已购 2；三行是不同 offer，互不扣减：每行最多 5 − 2 = 3
        assertThat(v.values()).allSatisfy(x -> assertThat(x.maxPurchasable()).isEqualTo(Quantity.of(3)));
    }
}
