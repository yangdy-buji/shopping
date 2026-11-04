package com.yuanyuan.trade.application.cart;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Quantity;
import com.yuanyuan.notification.api.AbandonedCartSource;
import com.yuanyuan.trade.api.CartApi;
import com.yuanyuan.trade.infrastructure.CartMetaTimeRow;
import com.yuanyuan.trade.infrastructure.TradeSqlMapper;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 弃购邮件只读来源（通知与统计 §2.1；变更 iteration-5 #158–#160）。 */
class AbandonedCartProviderTest {

    static final Instant UPDATED = Instant.parse("2026-11-04T10:00:00Z");
    static final LocalDateTime UPDATED_UTC = LocalDateTime.ofInstant(UPDATED, ZoneOffset.UTC);

    TradeSqlMapper sql = mock(TradeSqlMapper.class);
    CartApi carts = mock(CartApi.class);
    AbandonedCartProvider provider = new AbandonedCartProvider(sql, carts);

    static CartApi.CartResult cart(String... titles) {
        List<CartApi.CartLineView> lines = Arrays.stream(titles)
                .map(t -> new CartApi.CartLineView(
                        t,
                        1,
                        1,
                        1,
                        1,
                        "sku",
                        "NEW",
                        t,
                        null,
                        List.of(),
                        Quantity.ONE,
                        null,
                        null,
                        false,
                        true,
                        null,
                        null,
                        Map.of(),
                        List.of(),
                        List.of()))
                .toList();
        return new CartApi.CartResult(
                1,
                0,
                lines.isEmpty() ? List.of() : List.of(new CartApi.CartShopGroup(1, "Shop", lines, List.of())),
                List.of(),
                null,
                List.of(),
                Map.of(),
                Map.of(),
                List.of());
    }

    @Test
    void candidatesAreMappedToInstants() {
        CartMetaTimeRow row = new CartMetaTimeRow();
        row.userId = 7L;
        row.updatedAt = UPDATED_UTC;
        when(sql.cartsUpdatedBetween(
                        any(), any(), org.mockito.ArgumentMatchers.eq(5L), org.mockito.ArgumentMatchers.eq(10)))
                .thenReturn(List.of(row));
        assertThat(provider.candidates(UPDATED, UPDATED, 5L, 10))
                .containsExactly(new AbandonedCartSource.Candidate(7L, UPDATED));
    }

    @Test
    void listsAtMostTheRequestedTitlesAndCountsTheRest() {
        when(sql.cartUpdatedAt(7L)).thenReturn(UPDATED_UTC);
        when(carts.list(new CartApi.CartOwner(7L, null))).thenReturn(cart("A", "B", "C", "D"));
        AbandonedCartSource.Digest d = provider.digest(7L, UPDATED, 3).orElseThrow();
        assertThat(d.titles()).containsExactly("A", "B", "C");
        assertThat(d.moreCount()).isEqualTo(1);
    }

    @Test
    void skipsWhenTheCartWasUpdatedAgain() {
        when(sql.cartUpdatedAt(7L)).thenReturn(UPDATED_UTC.plusMinutes(1));
        assertThat(provider.digest(7L, UPDATED, 3)).isEmpty();
        verify(carts, never()).list(any());
    }

    /** 部分结算：下单在前、删行更新 cart_meta 在后，回看 1 小时。 */
    @Test
    void ordersFromJustBeforeTheLastUpdateCount() {
        when(sql.cartUpdatedAt(7L)).thenReturn(UPDATED_UTC);
        when(sql.countParentOrdersSince(7L, UPDATED_UTC.minus(AbandonedCartProvider.ORDER_GRACE)))
                .thenReturn(1);
        assertThat(provider.digest(7L, UPDATED, 3)).isEmpty();
        verify(carts, never()).list(any());
    }

    @Test
    void skipsWhenNothingIsStillPurchasable() {
        when(sql.cartUpdatedAt(7L)).thenReturn(UPDATED_UTC);
        when(carts.list(new CartApi.CartOwner(7L, null))).thenReturn(cart());
        assertThat(provider.digest(7L, UPDATED, 3)).isEmpty();
    }
}
