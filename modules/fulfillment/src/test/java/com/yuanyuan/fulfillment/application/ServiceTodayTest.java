package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.site.SiteContext;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** 变更 iteration-5 #835：服务预约的“今天”按站点业务日，不按 UTC 日期。 */
class ServiceTodayTest {

    @Test
    void todayFollowsTheSiteBusinessDayNotTheUtcDate() {
        // UTC 已是 12-08 01:00；站点业务日时区里还是前一天或同一天，以站点为准
        Instant instant = Instant.parse("2026-12-08T01:00:00Z");
        Clock utc = Clock.fixed(instant, ZoneOffset.UTC);
        LocalDate expected = instant.atZone(SiteContext.businessZone()).toLocalDate();
        assertThat(ServiceSlots.today(utc)).isEqualTo(expected);
        if (SiteContext.businessZone().equals(SiteContext.DEFAULT_BUSINESS_ZONE)) {
            // 洛杉矶 12-07 17:00：比 UTC 日期早一天
            assertThat(ServiceSlots.today(utc)).isEqualTo(LocalDate.parse("2026-12-07"));
        }
    }
}
