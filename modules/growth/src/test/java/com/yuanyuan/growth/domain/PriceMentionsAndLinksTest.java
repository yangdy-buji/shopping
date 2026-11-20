package com.yuanyuan.growth.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.growth.api.Platform;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class PriceMentionsAndLinksTest {

    @Test
    void findsDollarAmountsWithPositions() {
        String text = "Now $19.99 (was $1,299.00), US$ 5 off. $20.";
        List<PriceMentions.Mention> m = PriceMentions.find(text);
        assertThat(m)
                .extracting(PriceMentions.Mention::amount)
                .containsExactly(
                        new BigDecimal("19.99"), new BigDecimal("1299.00"), new BigDecimal("5"), new BigDecimal("20"));
        assertThat(text.substring(m.get(0).start(), m.get(0).end())).isEqualTo("$19.99");
        assertThat(PriceMentions.matchesAny(new BigDecimal("19.9"), List.of(new BigDecimal("19.90"))))
                .isTrue();
        assertThat(PriceMentions.find("no prices, 100% cotton")).isEmpty();
    }

    @Test
    void campaignCodes() {
        assertThat(CampaignCodes.normalize(" BF2026_Kitchen ")).isEqualTo("bf2026_kitchen");
        assertThat(CampaignCodes.normalize("ab")).isNull();
        assertThat(CampaignCodes.normalize("bf-2026")).isNull();
    }

    @Test
    void variantLinksFollowTheLinkSpec() {
        assertThat(VariantLinks.utmContent(36L)).isEqualTo("pv_10");
        String l =
                VariantLinks.withUtm("https://www.vsmall.cc/p/fan-12?v=34", Platform.PINTEREST, "bf2026_kitchen", 36L);
        assertThat(l)
                .isEqualTo("https://www.vsmall.cc/p/fan-12?v=34&utm_source=pinterest&utm_medium=social"
                        + "&utm_campaign=bf2026_kitchen&utm_content=pv_10");
        assertThat(VariantLinks.postLink(Platform.PINTEREST, l, "https://go.vsmall.cc/x"))
                .isEqualTo(l);
        assertThat(VariantLinks.postLink(Platform.INSTAGRAM, l, "https://go.vsmall.cc/x"))
                .isNull();
        assertThat(VariantLinks.postLink(Platform.X, l, "https://go.vsmall.cc/x"))
                .isEqualTo("https://go.vsmall.cc/x");
    }
}
