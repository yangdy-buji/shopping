package com.yuanyuan.search.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.search.api.FloorType;
import com.yuanyuan.search.api.HomeApi.AnnouncementView;
import com.yuanyuan.search.api.MerchandisingAdminApi.SaveFloorCommand;
import com.yuanyuan.search.infrastructure.HomeConfigMapper;
import com.yuanyuan.search.infrastructure.HomeConfigRow;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 全站顶部公告（变更 iteration-5 #1044）：页面 SITE 下已发布、在生效时间内的第一条；没有就没有公告条（不再由前端拼文案）。
 * 公告借用 home_config 与楼层的发布流程，但只能放在 SITE，SITE 也只放公告；它不出现在首页楼层里。
 */
class HomeServiceAnnouncementTest {

    private static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");
    private static final LocalDateTime T = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);

    private final HomeConfigMapper floors = mock(HomeConfigMapper.class);
    private final SearchService search = mock(SearchService.class);
    private final HomeService service = new HomeService(floors, search, Clock.fixed(NOW, ZoneOffset.UTC));

    private static HomeConfigRow row(long id, String content, LocalDateTime startAt, LocalDateTime endAt) {
        HomeConfigRow r = new HomeConfigRow();
        r.id = id;
        r.page = "SITE";
        r.floorType = FloorType.ANNOUNCEMENT.name();
        r.content = content;
        r.status = "PUBLISHED";
        r.startAt = startAt;
        r.endAt = endAt;
        return r;
    }

    @Test
    void noAnnouncementConfiguredMeansNoBar() {
        when(floors.selectList(any())).thenReturn(List.of());
        assertThat(service.currentAnnouncement()).isEmpty();
    }

    @Test
    void returnsTheFirstActiveAnnouncementAndSkipsExpiredFutureAndInvalidOnes() {
        when(floors.selectList(any()))
                .thenReturn(List.of(
                        row(1, "{\"text\":\"已过期\"}", null, T.minusDays(1)),
                        row(2, "{\"text\":\"还没开始\"}", T.plusDays(1), null),
                        row(3, "{\"text\":\"\"}", null, null),
                        row(4, "{\"text\":\"春节期间照常发货\",\"link\":\"/help/shipping\"}", T.minusDays(1), T.plusDays(1)),
                        row(5, "{\"text\":\"排在后面的\"}", null, null)));

        assertThat(service.currentAnnouncement()).contains(new AnnouncementView("春节期间照常发货", "/help/shipping"));
    }

    @Test
    void resultIsCachedAndTheAnnouncementIsNotAHomeFloor() {
        when(floors.selectList(any())).thenReturn(List.of(row(1, "{\"text\":\"公告\"}", null, null)));

        assertThat(service.currentAnnouncement()).isPresent();
        assertThat(service.currentAnnouncement()).isPresent();
        verify(floors, times(1)).selectList(any());

        assertThat(service.getHome("SITE").floors()).isEmpty();
    }

    @Test
    void announcementsOnlyBelongToTheSitePageAndTheSitePageOnlyHoldsAnnouncements() {
        assertThatThrownBy(() -> service.saveFloor(new SaveFloorCommand(
                        null, null, "HOME", FloorType.ANNOUNCEMENT, null, Map.of("text", "x"), null, null, 1L)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("COMMON_INVALID_ARGUMENT"));
        assertThatThrownBy(() -> service.saveFloor(new SaveFloorCommand(
                        null, null, "SITE", FloorType.RECENTLY_VIEWED, null, Map.of(), null, null, 1L)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("COMMON_INVALID_ARGUMENT"));
    }

    /** 首屏文案（变更 iteration-5 #1045）：与公告同在页面 SITE，各取各的类型；没有配置时为空，买家端用内置文案。 */
    @Test
    void heroIsReadFromTheSitePageIndependentlyOfTheAnnouncement() {
        when(floors.selectList(any())).thenReturn(List.of());
        assertThat(service.currentHero()).isEmpty();
    }

    @Test
    void heroAndAnnouncementOnTheSamePageDoNotShadowEachOther() {
        HomeConfigRow hero =
                row(7, "{\"titleLine1\":\"把日子，\",\"titleLine2\":\"过得更顺手。\",\"ctaLink\":\"/c\"}", null, null);
        hero.floorType = FloorType.HERO.name();
        when(floors.selectList(any())).thenReturn(List.of(hero, row(8, "{\"text\":\"公告\"}", null, null)));

        assertThat(service.currentHero())
                .contains(new com.yuanyuan.search.api.HomeApi.HeroView(null, "把日子，", "过得更顺手。", null, null, "/c"));
        assertThat(service.currentAnnouncement()).contains(new AnnouncementView("公告", null));
        // 首屏文案只能放在 SITE
        assertThatThrownBy(() -> service.saveFloor(new SaveFloorCommand(
                        null, null, "HOME", FloorType.HERO, null, Map.of("titleLine1", "x"), null, null, 1L)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("COMMON_INVALID_ARGUMENT"));
    }
}
