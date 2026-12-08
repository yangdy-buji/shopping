package com.yuanyuan.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestIdFilterTest {

    @Test
    void generatesAnIdWhenThereIsNoTraceAndClearsItAfterwards() throws Exception {
        AtomicReference<String> seen = new AtomicReference<>();
        MockHttpServletResponse res = new MockHttpServletResponse();
        new RequestIdFilter()
                .doFilter(
                        new MockHttpServletRequest("GET", "/api/buyer/v1/x"),
                        res,
                        (rq, rs) -> seen.set(GlobalExceptionHandler.traceId()));
        assertThat(seen.get()).matches("[0-9a-f]{32}");
        assertThat(res.getHeader(RequestIdFilter.HEADER)).isEqualTo(seen.get());
        assertThat(MDC.get("trace_id")).isNull();
    }

    @Test
    void reusesASafeInboundIdAndIgnoresAnUnsafeOne() {
        assertThat(RequestIdFilter.requestId("abc-12345678")).isEqualTo("abc-12345678");
        assertThat(RequestIdFilter.requestId("bad id\nINJECT")).matches("[0-9a-f]{32}");
        assertThat(RequestIdFilter.requestId("short")).matches("[0-9a-f]{32}");
    }
}
