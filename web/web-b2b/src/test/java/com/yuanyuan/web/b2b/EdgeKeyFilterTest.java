package com.yuanyuan.web.b2b;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class EdgeKeyFilterTest {

    static final String A = "a".repeat(32);
    static final String B = "b".repeat(40);
    static final List<String> SPELLINGS = List.of(
            "/api/b2b/v1/config",
            "/api/b2b;x/v1/config",
            "/api;x=1/b2b/v1/config",
            "/api/%622b/v1/config",
            "//api/b2b/v1/config",
            "/api//b2b/v1/config");

    final JsonMapper json = JsonMapper.builder().build();

    EdgeKeyFilter filter(String... keys) {
        return new EdgeKeyFilter(List.of(keys), json, null, null);
    }

    record Result(MockHttpServletResponse response, String ip, boolean passed) {}

    static Result run(EdgeKeyFilter f, String uri, String key, String... clientIps) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", uri);
        req.setRemoteAddr("192.0.2.10");
        if (key != null) {
            req.addHeader("X-Edge-Key", key);
        }
        for (String ip : clientIps) {
            req.addHeader("X-Edge-Client-IP", ip);
        }
        MockHttpServletResponse res = new MockHttpServletResponse();
        AtomicReference<String> seen = new AtomicReference<>();
        MockFilterChain chain = new MockFilterChain();
        f.doFilter(req, res, (rq, rs) -> {
            seen.set(EdgeClient.ip((jakarta.servlet.http.HttpServletRequest) rq));
            chain.doFilter(rq, rs);
        });
        return new Result(res, seen.get(), seen.get() != null);
    }

    @Test
    void withoutConfiguredKeysEverythingIsUnavailable() throws Exception {
        for (EdgeKeyFilter f : List.of(filter(), filter("", "  "))) {
            for (String uri : SPELLINGS) {
                Result r = run(f, uri, A);
                assertThat(r.passed()).as(uri).isFalse();
                assertThat(r.response().getStatus()).as(uri).isEqualTo(503);
                JsonNode body = json.readTree(r.response().getContentAsString());
                assertThat(body.get("code").asString()).isEqualTo("B2B_EDGE_UNAVAILABLE");
                assertThat(r.response().getHeader("Cache-Control")).isEqualTo("no-store");
            }
        }
    }

    @Test
    void missingOrWrongKeyLooksLikeNotFound() throws Exception {
        EdgeKeyFilter f = filter(A, B);
        for (String uri : SPELLINGS) {
            for (String key : new String[] {null, "", "wrong", A + "x", A.substring(1), A + "," + B}) {
                Result r = run(f, uri, key);
                assertThat(r.passed()).as(uri).isFalse();
                assertThat(r.response().getStatus()).as(uri).isEqualTo(404);
                assertThat(r.response().getContentAsString())
                        .contains("COMMON_NOT_FOUND")
                        .doesNotContain("EDGE");
            }
        }
    }

    @Test
    void eitherKeyWorksDuringRotation() throws Exception {
        EdgeKeyFilter f = filter(" " + A + " ", B);
        for (String uri : SPELLINGS) {
            assertThat(run(f, uri, A).passed()).as(uri).isTrue();
            assertThat(run(f, uri, B).passed()).as(uri).isTrue();
        }
        assertThat(run(filter(B), SPELLINGS.getFirst(), A).passed()).isFalse();
    }

    @Test
    void otherAreasAreUntouched() throws Exception {
        for (String uri : List.of("/api/buyer/v1/cart", "/api/admin/v1/b2b/listings", "/api/b2bx/v1", "/actuator")) {
            assertThat(run(filter(), uri, null).passed()).as(uri).isTrue();
        }
    }

    /** 配得不合规：照常启动，整组密钥作废（合规的那把也不能用），只停 B2B；ERROR 日志不带密钥值。 */
    @Test
    void badConfigurationMakesOnlyB2bUnavailableWithoutLeakingTheKey() throws Exception {
        String weak = "s".repeat(31);
        for (String[] keys : List.of(new String[] {A, weak}, new String[] {A, B, "c".repeat(32)})) {
            Logger logger = (Logger) LoggerFactory.getLogger(EdgeKeyFilter.class);
            ListAppender<ILoggingEvent> appender = new ListAppender<>();
            appender.start();
            logger.addAppender(appender);
            EdgeKeyFilter f;
            try {
                f = filter(keys);
            } finally {
                logger.detachAppender(appender);
            }
            assertThat(appender.list).singleElement().satisfies(e -> {
                assertThat(e.getLevel()).isEqualTo(Level.ERROR);
                assertThat(e.getFormattedMessage()).contains("B2B_EDGE_KEYS").doesNotContain(keys);
            });
            for (String key : keys) {
                for (String uri : SPELLINGS) {
                    Result r = run(f, uri, key);
                    assertThat(r.passed()).as(uri).isFalse();
                    assertThat(r.response().getStatus()).as(uri).isEqualTo(503);
                    assertThat(r.response().getContentAsString()).contains("B2B_EDGE_UNAVAILABLE");
                }
            }
            assertThat(run(f, "/api/buyer/v1/cart", null).passed()).isTrue();
        }
    }

    // ---------------------------------------------------------------- 来源 IP

    @Test
    void clientIpIsTrustedOnlyWithACorrectKey() throws Exception {
        EdgeKeyFilter f = filter(A);
        String uri = SPELLINGS.getFirst();
        assertThat(run(f, uri, A, "203.0.113.7").ip()).isEqualTo("203.0.113.7");
        assertThat(run(f, uri, A, "2001:DB8::1").ip()).isEqualTo("2001:db8:0:0:0:0:0:1");
        assertThat(run(f, uri, A).ip()).isEqualTo("192.0.2.10");
        for (String bad : List.of("", "unknown", "example.com", "203.0.113.7:80", "203.0.113.7, 198.51.100.1")) {
            assertThat(run(f, uri, A, bad).ip()).as(bad).isEqualTo("192.0.2.10");
        }
        // 两个头：说不清哪个是 Function 写的，都不信
        assertThat(run(f, uri, A, "203.0.113.7", "198.51.100.1").ip()).isEqualTo("192.0.2.10");
        // 没经过密钥核对（其他区域）：伪造头无效
        assertThat(run(f, "/api/buyer/v1/cart", A, "203.0.113.7").ip()).isEqualTo("192.0.2.10");
    }
}
