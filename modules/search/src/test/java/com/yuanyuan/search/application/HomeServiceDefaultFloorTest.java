package com.yuanyuan.search.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.search.api.FloorType;
import com.yuanyuan.search.api.HomeApi.HomeView;
import com.yuanyuan.search.api.SearchApi.ItemCardView;
import com.yuanyuan.search.api.SortType;
import com.yuanyuan.search.infrastructure.HomeConfigMapper;
import com.yuanyuan.search.infrastructure.HomeConfigRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 首页没有任何有效楼层时（未配置、全部过期或无效）返回默认“新品”商品楼层，避免新环境首页空白；
 * 搜索不可用时默认楼层同样不展示（与商品楼层同口径，设计 05-搜索与导购“不可用时”）。
 */
class HomeServiceDefaultFloorTest {

    private static final Instant NOW = Instant.parse("2026-11-10T12:00:00Z");

    private final HomeConfigMapper floors = mock(HomeConfigMapper.class);
    private final SearchService search = mock(SearchService.class);
    private final HomeService service = new HomeService(floors, search, Clock.fixed(NOW, ZoneOffset.UTC));

    private static ItemCardView card(long id) {
        return new ItemCardView(
                id,
                id,
                "p-" + id,
                id,
                "Item " + id,
                null,
                null,
                Money.of(new BigDecimal("9.99"), Currency.getInstance("USD")),
                null,
                false,
                1,
                1,
                true,
                false,
                List.of(),
                List.of("PHYSICAL"));
    }

    private static HomeConfigRow row(long id, FloorType type, String content, LocalDateTime endAt) {
        HomeConfigRow r = new HomeConfigRow();
        r.id = id;
        r.page = "HOME";
        r.floorType = type.name();
        r.content = content;
        r.status = "PUBLISHED";
        r.endAt = endAt;
        return r;
    }

    @Test
    void noFloorsConfiguredReturnsDefaultNewArrivals() {
        when(floors.selectList(any())).thenReturn(List.of());
        when(search.cardsByQuery(isNull(), isNull(), eq(SortType.NEWEST), eq(HomeService.DEFAULT_FLOOR_SIZE)))
                .thenReturn(List.of(card(1), card(2)));

        HomeView view = service.getHome("HOME");

        assertThat(view.floors()).singleElement().satisfies(f -> {
            assertThat(f.type()).isEqualTo(FloorType.PRODUCT_LIST);
            assertThat(f.id()).isEqualTo(HomeService.DEFAULT_FLOOR_ID);
            assertThat(f.items()).hasSize(2);
        });
    }

    @Test
    void expiredFloorsOnlyAlsoFallBackToDefault() {
        LocalDateTime past = LocalDateTime.ofInstant(NOW.minusSeconds(60), ZoneOffset.UTC);
        when(floors.selectList(any())).thenReturn(List.of(row(5, FloorType.RECENTLY_VIEWED, "{}", past)));
        when(search.cardsByQuery(isNull(), isNull(), eq(SortType.NEWEST), eq(HomeService.DEFAULT_FLOOR_SIZE)))
                .thenReturn(List.of(card(1)));

        assertThat(service.preview("HOME", null).floors())
                .singleElement()
                .satisfies(f -> assertThat(f.id()).isEqualTo(HomeService.DEFAULT_FLOOR_ID));
    }

    @Test
    void configuredFloorsSuppressDefault() {
        when(floors.selectList(any())).thenReturn(List.of(row(7, FloorType.RECENTLY_VIEWED, "{}", null)));

        HomeView view = service.getHome("HOME");

        assertThat(view.floors())
                .singleElement()
                .satisfies(f -> assertThat(f.id()).isEqualTo(7L));
        verify(search, never()).cardsByQuery(any(), any(), any(), any(Integer.class));
    }

    @Test
    void searchUnavailableShowsNoFloorAndDoesNotFail() {
        when(floors.selectList(any())).thenReturn(List.of());
        // cardsByQuery 在 OpenSearch 不可用时返回空列表（SearchService 内部吞掉不可用异常）
        when(search.cardsByQuery(any(), any(), any(), any(Integer.class))).thenReturn(List.of());

        assertThat(service.getHome("HOME").floors()).isEmpty();
    }

    @Test
    void categoryLandingHasNoDefault() {
        when(floors.selectList(any())).thenReturn(List.of());

        assertThat(service.getHome("CATEGORY_LANDING").floors()).isEmpty();
        verify(search, never()).cardsByQuery(any(), any(), any(), any(Integer.class));
    }
}
