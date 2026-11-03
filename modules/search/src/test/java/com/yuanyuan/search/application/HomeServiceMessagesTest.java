package com.yuanyuan.search.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.search.api.FloorType;
import com.yuanyuan.search.api.MerchandisingAdminApi.SaveFloorCommand;
import com.yuanyuan.search.domain.FloorContent;
import com.yuanyuan.search.infrastructure.HomeConfigMapper;
import com.yuanyuan.search.infrastructure.HomeConfigRow;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/**
 * 首页楼层维护的参数校验：错误码、资源 key 与英文文案（提示文案 I18N 第二阶段 · X 组，变更 iteration-4 #260–#264）。
 * 英文与迁移前写死的文案逐字一致。
 */
class HomeServiceMessagesTest {

    private final HomeConfigMapper floors = mock(HomeConfigMapper.class);
    private final HomeService service = new HomeService(floors, mock(SearchService.class), Clock.systemUTC());

    private static void expect(ThrowingCallable call, String code, String key, String message) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BizException.class, e -> {
            assertThat(e.code()).isEqualTo(code);
            assertThat(e.messageKey()).isEqualTo(key);
            assertThat(e.getMessage()).isEqualTo(message);
        });
    }

    private static SaveFloorCommand floor(
            Long id, String page, FloorType type, String title, Instant start, Instant end) {
        return new SaveFloorCommand(id, null, page, type, title, Map.of(), start, end, 9L);
    }

    @Test
    void saveFloorValidation() {
        String invalid = "COMMON_INVALID_ARGUMENT";
        expect(
                () -> service.saveFloor(floor(null, "HOME", null, null, null, null)),
                invalid,
                "COMMON_INVALID_ARGUMENT.search.floorTypeRequired",
                "type is required");
        expect(
                () -> service.saveFloor(floor(null, "HOME", FloorType.RECENTLY_VIEWED, "x".repeat(129), null, null)),
                invalid,
                "COMMON_INVALID_ARGUMENT.search.floorTitleTooLong",
                "title must be at most 128 characters");
        Instant t = Instant.parse("2026-11-03T00:00:00Z");
        expect(
                () -> service.saveFloor(floor(null, "HOME", FloorType.RECENTLY_VIEWED, null, t, t)),
                invalid,
                "COMMON_INVALID_ARGUMENT.search.floorTimeRange",
                "endAt must be after startAt");
        when(floors.selectById(3L)).thenReturn(new HomeConfigRow());
        expect(
                () -> service.saveFloor(floor(3L, "HOME", FloorType.RECENTLY_VIEWED, null, null, null)),
                invalid,
                "COMMON_INVALID_ARGUMENT.search.versionRequired",
                "version is required");
        expect(
                () -> service.saveFloor(floor(null, "NOPE", FloorType.RECENTLY_VIEWED, null, null, null)),
                invalid,
                "COMMON_INVALID_ARGUMENT.search.unknownPage",
                "unknown page");
    }

    @Test
    void floorContentLimits() {
        String invalid = "CMS_FLOOR_CONTENT_INVALID";
        expect(
                () -> FloorContent.categoryIds(Map.of("categoryIds", List.of())),
                invalid,
                "CMS_FLOOR_CONTENT_INVALID.categoryCount",
                "categoryIds must be 1-24");
        List<Long> many = LongStream.rangeClosed(1, 49).boxed().toList();
        expect(
                () -> FloorContent.productList(Map.of("productIds", many)),
                invalid,
                "CMS_FLOOR_CONTENT_INVALID.productCount",
                "productIds must be at most 48");
    }
}
