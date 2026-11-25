package com.yuanyuan.web.b2b;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;

class B2bAiSourceTest {

    final ListAppender<ILoggingEvent> events = new ListAppender<>();
    final Logger logger = (Logger) LoggerFactory.getLogger(B2bAiSource.class);

    @BeforeEach
    void listen() {
        events.start();
        logger.addAppender(events);
    }

    @AfterEach
    void stop() {
        logger.detachAppender(events);
    }

    @Test
    void onlyTheTrustedHeaderCounts() {
        B2bAiSource source = new B2bAiSource();
        MockHttpServletRequest ok = request("2001:db8::1");
        EdgeClient.trust(ok);
        assertThat(source.ip(ok)).isEqualTo("2001:db8:0:0:0:0:0:1");
        assertThat(events.list).isEmpty();
    }

    /** 没有头、头不合法、多个头、没过边缘密钥：都不拿直连 IP 顶替；告警只有一条，不带 IP。 */
    @Test
    void anythingElseIsNullWithOneWarning() {
        B2bAiSource source = new B2bAiSource();
        MockHttpServletRequest none = new MockHttpServletRequest();
        EdgeClient.trust(none);
        MockHttpServletRequest bad = request("not-an-ip");
        EdgeClient.trust(bad);
        MockHttpServletRequest two = request("203.0.113.1");
        two.addHeader(EdgeClient.HEADER, "203.0.113.2");
        EdgeClient.trust(two);
        for (MockHttpServletRequest r : new MockHttpServletRequest[] {none, bad, two, request("203.0.113.3")}) {
            r.setRemoteAddr("198.51.100.7");
            assertThat(source.ip(r)).isNull();
        }
        assertThat(events.list).hasSize(1);
        assertThat(events.list.getFirst().getFormattedMessage())
                .startsWith("CHAT_AI_SOURCE_UNKNOWN")
                .doesNotContain("198.51.100.7");
    }

    private static MockHttpServletRequest request(String ip) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.addHeader(EdgeClient.HEADER, ip);
        return r;
    }
}
