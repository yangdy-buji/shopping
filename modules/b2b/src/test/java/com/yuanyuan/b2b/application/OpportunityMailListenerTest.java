package com.yuanyuan.b2b.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 内部邮件里访客填的市场不带可点的网址。 */
class OpportunityMailListenerTest {

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://evil.example/x?a=b",
                "HTTP://EVIL.example",
                "www.evil.example/login",
                "evil-login.com",
                "a.b.evil.xyz/path",
                "javascript://x"
            })
    void linksAreRemoved(String link) {
        assertThat(OpportunityMailListener.withoutLinks("US " + link + " market"))
                .isEqualTo("US [链接] market");
    }

    @Test
    void ordinaryMarketsStay() {
        for (String m : new String[] {"United States", "U.S.A.", "St. Louis, MO", "美国、加拿大", "EU/UK", "Asia-Pacific"}) {
            assertThat(OpportunityMailListener.withoutLinks(m)).isEqualTo(m);
        }
        assertThat(OpportunityMailListener.withoutLinks(null)).isEmpty();
    }
}
