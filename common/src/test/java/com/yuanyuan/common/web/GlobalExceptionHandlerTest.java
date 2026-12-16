package com.yuanyuan.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.ShopMessages;
import jakarta.servlet.DispatcherType;
import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.support.ReloadableResourceBundleMessageSource;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import tools.jackson.databind.json.JsonMapper;

/** 错误体一律 JSON，不受 Accept 影响；媒体类型不合 415 / 406，不打 ERROR。 */
class GlobalExceptionHandlerTest {

    @RestController
    static class Controllers {
        @GetMapping("/data")
        Map<String, String> data() {
            return Map.of("a", "b");
        }

        @PostMapping("/data")
        Map<String, String> write(@RequestBody Map<String, String> body) {
            return body;
        }

        @GetMapping("/gone")
        Map<String, String> gone() throws Exception {
            throw new AsyncRequestNotUsableException("Response not usable after response errors.");
        }

        @GetMapping("/locked")
        Map<String, String> locked() {
            throw new CannotAcquireLockException("Deadlock found when trying to get lock");
        }

        @GetMapping("/missing")
        Map<String, String> missing() {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
    }

    final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    final Logger logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
    MockMvc mvc;

    static ShopMessages messages() {
        ReloadableResourceBundleMessageSource source = new ReloadableResourceBundleMessageSource();
        source.setBasename("classpath:i18n/messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        return new ShopMessages(source);
    }

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new Controllers())
                .setControllerAdvice(new GlobalExceptionHandler(messages()))
                .build();
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(logs);
        MDC.clear();
    }

    MockHttpServletResponse get(String path, String accept) throws Exception {
        return mvc.perform(MockMvcRequestBuilders.get(path).header("Accept", accept))
                .andReturn()
                .getResponse();
    }

    @Test
    void mediaTypesWeCannotProduceOrReadAreClientErrors() throws Exception {
        MockHttpServletResponse notAcceptable = get("/data", "application/pdf");
        assertThat(notAcceptable.getStatus()).isEqualTo(406);
        MockHttpServletResponse unsupported = mvc.perform(MockMvcRequestBuilders.post("/data")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("x"))
                .andReturn()
                .getResponse();
        assertThat(unsupported.getStatus()).isEqualTo(415);
        for (MockHttpServletResponse r : new MockHttpServletResponse[] {notAcceptable, unsupported}) {
            assertThat(r.getContentType()).startsWith("application/json");
            assertThat(r.getContentAsString()).contains("COMMON_INVALID_ARGUMENT");
        }
        assertThat(logs.list).noneMatch(e -> e.getLevel().isGreaterOrEqual(Level.WARN));
    }

    @Test
    void errorsAreJsonWhateverTheAcceptHeader() throws Exception {
        for (String accept : new String[] {"application/pdf", "text/event-stream", "text/html", "*/*"}) {
            MockHttpServletResponse r = get("/missing", accept);
            assertThat(r.getStatus()).as(accept).isEqualTo(404);
            assertThat(r.getContentType()).as(accept).startsWith("application/json");
            assertThat(r.getContentAsString()).contains("COMMON_NOT_FOUND");
        }
    }

    @Test
    void filterRejectionsCarryTheTraceIdAndAreNotCached() throws Exception {
        MDC.put("trace_id", "trace-1");
        FilterErrors errors = new FilterErrors(JsonMapper.builder().build(), messages(), null);
        MockHttpServletResponse r = new MockHttpServletResponse();
        errors.tooLarge(new MockHttpServletRequest(), r);
        assertThat(r.getStatus()).isEqualTo(413);
        assertThat(r.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(r.getContentType()).startsWith("application/json");
        assertThat(r.getContentAsString())
                .contains("\"traceId\":\"trace-1\"")
                .contains("\"message\":\"The request is too large.\"");
    }

    /** SSE 对端断开：不论以哪种分发送回来都不是故障，不打 ERROR。 */
    @Test
    void aClientThatWentAwayIsNotAnError() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler(messages());
        for (DispatcherType type : DispatcherType.values()) {
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.setDispatcherType(type);
            assertThat(handler.handleUnexpected(
                            new AsyncRequestNotUsableException("Response not usable after response errors."),
                            Locale.US,
                            request,
                            new MockHttpServletResponse()))
                    .isNull();
        }
        assertThat(logs.list).noneMatch(e -> e.getLevel() == Level.ERROR);
        // 普通请求里的写失败仍按故障处理
        assertThat(handler.handleUnexpected(
                        new IOException("Broken pipe"),
                        Locale.US,
                        new MockHttpServletRequest(),
                        new MockHttpServletResponse()))
                .isNotNull();
        assertThat(logs.list).anyMatch(e -> e.getLevel() == Level.ERROR);
    }

    /** SSE 对端断开与收尾同时发生：分发类型不是 ASYNC 也一样，不写响应、不打 ERROR。 */
    @Test
    void aGoneSseClientIsNotAnError() throws Exception {
        assertThat(get("/gone", "text/event-stream").getContentAsString()).isEmpty();
        assertThat(logs.list).noneMatch(e -> e.getLevel() == Level.ERROR);
    }

    /** 响应已是事件流或已提交：不写 JSON 错误体（写不进去只会二次异常），按级别记日志后直接结束。 */
    @Test
    void noJsonBodyOnceTheStreamHasStartedOrTheResponseIsCommitted() throws Exception {
        GlobalExceptionHandler handler = new GlobalExceptionHandler(messages());
        MockHttpServletResponse stream = new MockHttpServletResponse();
        stream.setContentType("text/event-stream;charset=UTF-8");
        MockHttpServletResponse committed = new MockHttpServletResponse();
        committed.getWriter().flush();
        committed.setCommitted(true);
        for (MockHttpServletResponse r : new MockHttpServletResponse[] {stream, committed}) {
            assertThat(handler.handleUnexpected(
                            new IllegalStateException("redis timeout"), Locale.US, new MockHttpServletRequest(), r))
                    .isNull();
            assertThat(handler.handleBiz(new BizException(CommonError.COMMON_NOT_FOUND), Locale.US, r))
                    .isNull();
        }
        assertThat(logs.list).anyMatch(e -> e.getLevel() == Level.ERROR);
        assertThat(logs.list).anyMatch(e -> e.getLevel() == Level.WARN);
        // 还没开始写时仍是 JSON 错误体
        assertThat(handler.handleUnexpected(
                        new IllegalStateException("x"),
                        Locale.US,
                        new MockHttpServletRequest(),
                        new MockHttpServletResponse()))
                .isNotNull();
    }

    /** 并发请求死锁（cn-#75）：事务已回滚，回 409 让调用方重试，不算服务端错误。 */
    @Test
    void databaseLockConflictIsRetryable409() throws Exception {
        MockHttpServletResponse r = get("/locked", "application/json");
        assertThat(r.getStatus()).isEqualTo(409);
        assertThat(r.getContentAsString()).contains("COMMON_CONFLICT", "Another request is updating the same data");
        assertThat(logs.list).noneMatch(e -> e.getLevel() == Level.ERROR);
    }
}
