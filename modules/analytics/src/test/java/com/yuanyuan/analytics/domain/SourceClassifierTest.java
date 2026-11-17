package com.yuanyuan.analytics.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.analytics.domain.SourceClassifier.Input;
import com.yuanyuan.analytics.domain.SourceClassifier.Source;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SourceClassifierTest {

    static final Set<String> SITE = Set.of("www.vsmall.cc", "go.vsmall.cc");

    static Source referrer(String host) {
        return SourceClassifier.classify(new Input(null, null, null, null, host), SITE);
    }

    @Test
    void utmWinsLowercasedAndTruncated() {
        Source s = SourceClassifier.classify(
                new Input(" Pinterest ", "SOCIAL", "BF2026_Kitchen", "pv_8f3a2c", "www.google.com"), SITE);
        assertThat(s)
                .isEqualTo(
                        new Source("pinterest", "social", "bf2026_kitchen", "pv_8f3a2c", "google.com", false, false));
        Source longOne = SourceClassifier.classify(new Input("x".repeat(40), null, "c".repeat(80), null, null), SITE);
        assertThat(longOne.source()).hasSize(32);
        assertThat(longOne.campaign()).hasSize(64);
        // 非枚举的 utm_source 原样保存（小写）
        assertThat(SourceClassifier.classify(new Input("MyNewsletter", null, null, null, null), SITE)
                        .source())
                .isEqualTo("mynewsletter");
    }

    @Test
    void blankUtmSourceFallsBackToReferrer() {
        Source s = SourceClassifier.classify(new Input("  ", "social", "c", null, "www.bing.com"), SITE);
        assertThat(s.source()).isEqualTo("bing");
        assertThat(s.medium()).isEqualTo("organic");
        assertThat(s.campaign()).isNull();
    }

    @ParameterizedTest
    @CsvSource({
        "www.google.com, google, organic",
        "google.co.uk, google, organic",
        "www.bing.com, bing, organic",
        "duckduckgo.com, duckduckgo, organic",
        "l.instagram.com, instagram, social",
        "m.facebook.com, facebook, social",
        "www.pinterest.com, pinterest, social",
        "pin.it, pinterest, social",
        "t.co, x, social",
        "www.tiktok.com, tiktok, social",
        "www.youtube.com, youtube, social",
        "blog.example.org, example.org, referral",
        "news.example.co.uk:8443, example.co.uk, referral"
    })
    void referrerClassification(String host, String source, String medium) {
        Source s = referrer(host);
        assertThat(s.source()).isEqualTo(source);
        assertThat(s.medium()).isEqualTo(medium);
        assertThat(s.direct()).isFalse();
        assertThat(s.internal()).isFalse();
    }

    @Test
    void noReferrerIsDirect() {
        assertThat(referrer(null)).isEqualTo(new Source("direct", "none", null, null, null, true, false));
        assertThat(referrer("   ")).isEqualTo(new Source("direct", "none", null, null, null, true, false));
        // 不像主机名的值按无来源处理
        assertThat(referrer("evil host/<script>").direct()).isTrue();
    }

    @Test
    void ownSiteReferrerIsInternal() {
        assertThat(referrer("www.vsmall.cc").internal()).isTrue();
        assertThat(referrer("vsmall.cc").internal()).isTrue(); // 站点主机去掉 www. 后比较：裸域与各子域名都是本站
        assertThat(referrer("go.vsmall.cc").internal()).isTrue();
        assertThat(referrer("admin.vsmall.cc").internal()).isTrue();
        assertThat(referrer("notvsmall.cc").internal()).isFalse();
        assertThat(SourceClassifier.classify(new Input(null, null, null, null, "localhost:8000"), Set.of("localhost"))
                        .internal())
                .isTrue();
        // 站内跳转但带 UTM：按 UTM 记（例如站内横幅带活动参数）
        assertThat(SourceClassifier.classify(new Input("email", null, null, null, "www.vsmall.cc"), SITE)
                        .internal())
                .isFalse();
    }
}
