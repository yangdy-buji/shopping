package fixture;

import com.yuanyuan.common.site.SiteContext;
import java.time.ZoneId;
import org.springframework.scheduling.annotation.Scheduled;

class BusinessZoneFixture {

    // ruleid: business-zone-explicit
    static final ZoneId BAD = ZoneId.of("America/Los_Angeles");

    // ok: business-zone-explicit
    static final ZoneId GOOD = SiteContext.businessZone();

    // ruleid: business-zone-explicit
    @Scheduled(cron = "0 0 3 * * *", zone = "America/Los_Angeles")
    void badJob() {}

    // ok: business-zone-explicit
    @Scheduled(cron = "0 0 3 * * *", zone = "${shop.site.business-zone}")
    void goodJob() {}

    String fallback(String tz) {
        // ruleid: business-zone-explicit
        String a = tz == null ? "America/Los_Angeles" : tz;
        // ok: business-zone-explicit
        String b = tz == null ? SiteContext.businessZone().getId() : tz;
        // ok: business-zone-explicit
        String c = "Store metrics for one business day (America/Los_Angeles)";
        return a + b + c;
    }
}
