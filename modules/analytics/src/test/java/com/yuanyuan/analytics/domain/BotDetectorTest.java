package com.yuanyuan.analytics.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BotDetectorTest {

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Pinterestbot/1.0 (+http://www.pinterest.com/bot.html)",
                "facebookexternalhit/1.1 (+http://www.facebook.com/externalhit_uatext.php)",
                "Twitterbot/1.0",
                "Slackbot-LinkExpanding 1.0 (+https://api.slack.com/robots)",
                "Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)",
                "curl/8.7.1",
                "python-requests/2.32.3",
                "WhatsApp/2.23.20.0",
                "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) HeadlessChrome/130.0 Safari/537.36",
                ""
            })
    void knownBotsAndPreviewFetchers(String ua) {
        assertThat(BotDetector.isBot(ua)).as(ua).isTrue();
    }

    @Test
    void browsersAreNotBots() {
        assertThat(BotDetector.isBot(
                        "Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko)"
                                + " Version/18.1 Mobile/15E148 Safari/604.1"))
                .isFalse();
        assertThat(BotDetector.isBot(
                        "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) AppleWebKit/537.36 Chrome/130.0 Safari/537.36"))
                .isFalse();
        assertThat(BotDetector.isBot(null)).isTrue();
    }

    @Test
    void deviceClasses() {
        assertThat(BotDetector.deviceClass("Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) Mobile/15E148"))
                .isEqualTo(BotDetector.MOBILE);
        assertThat(BotDetector.deviceClass(
                        "Mozilla/5.0 (Linux; Android 15; Pixel 9) Chrome/130.0 Mobile Safari/537.36"))
                .isEqualTo(BotDetector.MOBILE);
        assertThat(BotDetector.deviceClass("Mozilla/5.0 (iPad; CPU OS 17_0 like Mac OS X)"))
                .isEqualTo(BotDetector.TABLET);
        assertThat(BotDetector.deviceClass("Mozilla/5.0 (Linux; Android 14; SM-X710) Chrome/130.0 Safari/537.36"))
                .isEqualTo(BotDetector.TABLET);
        assertThat(BotDetector.deviceClass("Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/130.0"))
                .isEqualTo(BotDetector.DESKTOP);
        assertThat(BotDetector.deviceClass("Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5)"))
                .isEqualTo(BotDetector.DESKTOP);
        assertThat(BotDetector.deviceClass("curl/8.7.1")).isEqualTo(BotDetector.UNKNOWN);
        assertThat(BotDetector.deviceClass(null)).isEqualTo(BotDetector.UNKNOWN);
    }
}
