package com.yuanyuan.common;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.yuanyuan.common.web.auth.CsrfFilter;
import jakarta.servlet.http.Cookie;
import java.time.Clock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationContext;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** CsrfFilter 的接线：shop.env 与 shop.b2b.allowed-origins 决定 B2B 写请求的 Origin 校验，没配而又必须校验时启动告警一次。 */
class B2bOriginWiringTest {

    static final String SITE = "https://site.example.test";

    final Logger logger = (Logger) LoggerFactory.getLogger(CommonConfiguration.WebAuthConfiguration.class);
    final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withUserConfiguration(CommonConfiguration.WebAuthConfiguration.class)
            // 与 SpringApplication 一致：逗号分隔的配置按列表注入
            .withInitializer(
                    c -> c.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance()))
            .withBean(Clock.class, Clock::systemUTC);

    @BeforeEach
    void capture() {
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void release() {
        logger.detachAppender(appender);
    }

    @ParameterizedTest
    @ValueSource(strings = {"local", "test", "dev", "DEV", "Local"})
    void emptyListIsSkippedInDevelopmentEnvironments(String env) {
        runner.withPropertyValues("shop.env=" + env, "shop.b2b.allowed-origins=")
                .run(c -> {
                    assertThat(write(c, null)).isEqualTo(200);
                    assertThat(warnings()).isZero();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"staging", "prod", "PROD", "production", "e2e", "unknown", "devel", ""})
    void emptyListRejectsWritesEverywhereElseAndWarnsOnce(String env) {
        runner.withPropertyValues("shop.env=" + env, "shop.b2b.allowed-origins=")
                .run(c -> {
                    assertThat(write(c, SITE)).isEqualTo(403);
                    assertThat(write(c, null)).isEqualTo(403);
                    assertThat(warnings()).isEqualTo(1);
                });
    }

    @Test
    void whitespaceAroundTheEnvironmentIsIgnored() {
        assertThat(CsrfFilter.b2bOriginOptional(" Dev ")).isTrue();
        assertThat(CsrfFilter.b2bOriginOptional(" prod ")).isFalse();
        assertThat(CsrfFilter.b2bOriginOptional(null)).isFalse();
    }

    /** 配了来源：任何环境都校验，不告警；多个来源按逗号拆。 */
    @ParameterizedTest
    @ValueSource(strings = {"dev", "staging", "prod"})
    void configuredOriginsAreCheckedInEveryEnvironment(String env) {
        runner.withPropertyValues("shop.env=" + env, "shop.b2b.allowed-origins=" + SITE + ", https://b2b.example.test")
                .run(c -> {
                    assertThat(write(c, SITE)).isEqualTo(200);
                    assertThat(write(c, "https://b2b.example.test")).isEqualTo(200);
                    assertThat(write(c, "https://evil.test")).isEqualTo(403);
                    assertThat(write(c, null)).isEqualTo(403);
                    assertThat(warnings()).isZero();
                });
    }

    private long warnings() {
        return appender.list.stream()
                .filter(e ->
                        e.getLevel() == Level.WARN && e.getFormattedMessage().contains("B2B_ALLOWED_ORIGINS"))
                .count();
    }

    private static int write(ApplicationContext context, String origin) throws Exception {
        CsrfFilter filter = (CsrfFilter)
                context.getBean("csrfFilter", FilterRegistrationBean.class).getFilter();
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/b2b/v1/x");
        req.setCookies(new Cookie(CsrfFilter.COOKIE, "t"));
        req.addHeader(CsrfFilter.HEADER, "t");
        if (origin != null) {
            req.addHeader("Origin", origin);
        }
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, new MockFilterChain());
        return res.getStatus();
    }
}
