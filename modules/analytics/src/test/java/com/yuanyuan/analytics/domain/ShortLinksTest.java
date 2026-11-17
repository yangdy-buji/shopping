package com.yuanyuan.analytics.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ShortLinksTest {

    static final String BUYER = "https://www.vsmall.cc";

    @Test
    void onlyOwnBuyerSiteIsAllowed() {
        assertThat(ShortLinks.targetAllowed("https://www.vsmall.cc/p/kettle-1", BUYER))
                .isTrue();
        assertThat(ShortLinks.targetAllowed("https://WWW.VSMALL.CC/", BUYER)).isTrue();
        assertThat(ShortLinks.targetAllowed("https://www.vsmall.cc:443/c/x", BUYER))
                .isTrue();
        assertThat(ShortLinks.targetAllowed("https://evil.example.com/x", BUYER))
                .isFalse();
        assertThat(ShortLinks.targetAllowed("http://www.vsmall.cc/p/x", BUYER)).isFalse();
        assertThat(ShortLinks.targetAllowed("https://www.vsmall.cc.evil.com/", BUYER))
                .isFalse();
        assertThat(ShortLinks.targetAllowed("https://www.vsmall.cc@evil.com/", BUYER))
                .isFalse();
        assertThat(ShortLinks.targetAllowed("https://user@www.vsmall.cc/", BUYER))
                .isFalse();
        assertThat(ShortLinks.targetAllowed("https://vsmall.cc/p/x", BUYER)).isFalse();
        assertThat(ShortLinks.targetAllowed("https://www.vsmall.cc:8443/p/x", BUYER))
                .isFalse();
        assertThat(ShortLinks.targetAllowed("//www.vsmall.cc/p", BUYER)).isFalse();
        assertThat(ShortLinks.targetAllowed("/p/x", BUYER)).isFalse();
        assertThat(ShortLinks.targetAllowed("javascript:alert(1)", BUYER)).isFalse();
        assertThat(ShortLinks.targetAllowed("https://www.vsmall.cc/" + "x".repeat(1100), BUYER))
                .isFalse();
        assertThat(ShortLinks.targetAllowed(null, BUYER)).isFalse();
        // 本机端口方式：买家站是 http://localhost:8000
        assertThat(ShortLinks.targetAllowed("http://localhost:8000/p/x", "http://localhost:8000"))
                .isTrue();
        assertThat(ShortLinks.targetAllowed("http://localhost:9000/p/x", "http://localhost:8000"))
                .isFalse();
    }

    @Test
    void resolvedUrlAppendsUtmAndShortLinkId() {
        Map<String, String> utm = new LinkedHashMap<>();
        utm.put("utm_source", "instagram");
        utm.put("utm_medium", "social");
        utm.put("utm_campaign", "bf 2026");
        assertThat(ShortLinks.resolvedUrl("https://www.vsmall.cc/p/kettle-1?v=2", utm, "9QxT1a"))
                .isEqualTo("https://www.vsmall.cc/p/kettle-1?v=2&utm_source=instagram&utm_medium=social"
                        + "&utm_campaign=bf+2026&utm_id=sl_9QxT1a");
        // 目标已带的参数优先；旧的 utm_id 被本短链覆盖；锚点保留
        assertThat(ShortLinks.resolvedUrl(
                        "https://www.vsmall.cc/c/x?utm_source=pinterest&utm_id=old#top", utm, "AbC123"))
                .isEqualTo("https://www.vsmall.cc/c/x?utm_source=pinterest&utm_medium=social&utm_campaign=bf+2026"
                        + "&utm_id=sl_AbC123#top");
        assertThat(ShortLinks.resolvedUrl("https://www.vsmall.cc", Map.of(), "AbC123"))
                .isEqualTo("https://www.vsmall.cc/?utm_id=sl_AbC123");
    }

    @Test
    void codes() {
        String c = ShortLinks.newCode();
        assertThat(c).hasSize(6).matches("[A-Za-z0-9]{6}");
        assertThat(ShortLinks.validCode(c)).isTrue();
        assertThat(ShortLinks.validCode("abc")).isFalse();
        assertThat(ShortLinks.validCode("abc-12")).isFalse();
        assertThat(ShortLinks.validCode("a".repeat(11))).isFalse();
        assertThat(ShortLinks.validCode(null)).isFalse();
    }
}
