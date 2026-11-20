package com.yuanyuan.selection.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.selection.domain.ReviewRules.Expectation;
import java.math.BigDecimal;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 采纳率与命中率口径（平台 SPI X4，设计变更 platform-spi #664）。 */
class HitRulesTest {

    static final Expectation E =
            new Expectation(new BigDecimal("10"), new BigDecimal("30"), BigDecimal.ZERO, BigDecimal.ZERO);

    @Test
    void outcomeComparesThirtyDayUnitsWithTheLowerBound() {
        assertThat(HitRules.outcome(E, 10)).isEqualTo(HitRules.MET);
        assertThat(HitRules.outcome(E, 9)).isEqualTo(HitRules.MISSED);
        assertThat(HitRules.outcome(null, 99)).isEqualTo(HitRules.NO_EXPECTATION);
        assertThat(HitRules.evaluable(HitRules.DELISTED)).isFalse();
    }

    @Test
    void listingHits() {
        assertThat(HitRules.aiListingHit("LIST", HitRules.MET)).contains(true);
        assertThat(HitRules.aiListingHit("LIST", HitRules.MISSED)).contains(false);
        assertThat(HitRules.aiListingHit("SKIP", HitRules.MISSED)).contains(true);
        assertThat(HitRules.aiListingHit("WATCH", HitRules.MET)).contains(false);
        assertThat(HitRules.aiListingHit("LIST", HitRules.NO_EXPECTATION)).isEmpty();
        assertThat(HitRules.aiListingHit(null, HitRules.MET)).isEmpty();
        assertThat(HitRules.aiListingHit("OTHER", HitRules.MET)).isEmpty();
    }

    @Test
    void listingAdoption() {
        assertThat(HitRules.listingAdopted("LIST", "LIST")).isTrue();
        assertThat(HitRules.listingAdopted("WATCH", "WATCH")).isTrue();
        assertThat(HitRules.listingAdopted("SKIP", "REJECT")).isTrue();
        assertThat(HitRules.listingAdopted("SKIP", "LIST")).isFalse();
        assertThat(HitRules.listingAdopted(null, "LIST")).isFalse();
        assertThat(HitRules.listingAdopted("OTHER", "LIST")).isFalse();
    }

    @Test
    void reviewHits() {
        assertThat(HitRules.aiReviewHit("DELIST", HitRules.MISSED)).contains(true);
        assertThat(HitRules.aiReviewHit("DELIST", HitRules.MET)).contains(false);
        assertThat(HitRules.aiReviewHit("KEEP", HitRules.MET)).contains(true);
        assertThat(HitRules.aiReviewHit("BOOST", HitRules.MISSED)).contains(false);
        assertThat(HitRules.aiReviewHit("DELIST", HitRules.DELISTED)).isEmpty();
        assertThat(HitRules.humanReviewHit(HitRules.MET)).isEqualTo(Optional.of(true));
        assertThat(HitRules.humanReviewHit(HitRules.DELISTED)).isEmpty();
    }
}
