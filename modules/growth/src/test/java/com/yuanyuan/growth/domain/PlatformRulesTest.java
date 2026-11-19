package com.yuanyuan.growth.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.growth.api.Platform;
import java.util.List;
import org.junit.jupiter.api.Test;

class PlatformRulesTest {

    @Test
    void everyPlatformHasLimits() {
        for (Platform p : Platform.values()) {
            assertThat(PlatformRules.limits(p)).as(p.name()).isNotNull();
        }
        assertThat(PlatformRules.limits(Platform.INSTAGRAM).clickableLink()).isFalse();
        assertThat(PlatformRules.limits(Platform.TIKTOK).clickableLink()).isFalse();
        assertThat(PlatformRules.limits(Platform.PINTEREST).clickableLink()).isTrue();
    }

    @Test
    void xCountsLinksAsTwentyThreeAndHashtagsWithSpaces() {
        String link = "https://go.vsmall.cc/AbC123?very=long&query=string";
        // "Hello"(5) + " #a #bc"(7) + " " + 23
        assertThat(PlatformRules.composedLength(Platform.X, "Hello", List.of("a", "bc"), link))
                .isEqualTo(5 + 7 + 1 + 23);
        // Instagram 不把链接放进正文
        assertThat(PlatformRules.composedLength(Platform.INSTAGRAM, "Hello", List.of(), link))
                .isEqualTo(5);
    }

    @Test
    void violationsCoverLengthHashtagsAndMedia() {
        String longText = "a".repeat(281);
        assertThat(PlatformRules.violations(Platform.X, longText, List.of(), null, 0))
                .containsExactly("TEXT_TOO_LONG");
        assertThat(PlatformRules.violations(
                        Platform.X, "ok", List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11"), null, 5))
                .containsExactly("TOO_MANY_HASHTAGS", "TOO_MANY_MEDIA");
        assertThat(PlatformRules.violations(Platform.PINTEREST, "ok", List.of(), null, 0))
                .containsExactly("MEDIA_REQUIRED");
        assertThat(PlatformRules.violations(Platform.FACEBOOK, "ok", List.of(), null, 0))
                .isEmpty();
    }

    @Test
    void fitDropsHashtagsBeforeTruncatingText() {
        String text = "word ".repeat(60).strip(); // 299 字符
        PlatformRules.Fitted f =
                PlatformRules.fit(Platform.X, text, List.of("#Kitchen", "gift ideas", "#kitchen"), null);
        assertThat(PlatformRules.composedLength(Platform.X, f.text(), f.hashtags(), null))
                .isLessThanOrEqualTo(280);
        assertThat(f.hashtags()).isEmpty();
        assertThat(f.text()).endsWith("…");
        PlatformRules.Fitted ok =
                PlatformRules.fit(Platform.INSTAGRAM, "Short", List.of("#Kitchen", "gift ideas", "#kitchen"), null);
        assertThat(ok.text()).isEqualTo("Short");
        assertThat(ok.hashtags()).containsExactly("Kitchen", "giftideas");
    }

    @Test
    void normalizeHashtagsStripsHashAndPunctuation() {
        assertThat(PlatformRules.normalizeHashtags(List.of("##Home-Decor", " ", "home_decor", "HomeDecor")))
                .containsExactly("HomeDecor", "home_decor");
    }
}
