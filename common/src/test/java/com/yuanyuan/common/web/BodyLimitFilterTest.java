package com.yuanyuan.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/** 传输层请求体上限（变更 iteration-5 #855）：按路径前缀生效、豁免路径不经过、声明过大或实际过大都 413、未超限原样交给后面。 */
class BodyLimitFilterTest {

    final BodyLimitFilter filter = new BodyLimitFilter(
            List.of("/open/", "/mcp"),
            Set.of("/open/uploads"),
            () -> 8,
            new FilterErrors(JsonMapper.builder().build(), null, null));

    static MockHttpServletRequest post(String path, byte[] body, boolean declareLength) {
        MockHttpServletRequest r = new MockHttpServletRequest("POST", path) {
            @Override
            public long getContentLengthLong() {
                return declareLength ? body.length : -1;
            }
        };
        r.setContent(body);
        return r;
    }

    MockHttpServletResponse run(MockHttpServletRequest request, MockFilterChain chain) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);
        return response;
    }

    @Test
    void declaredOrActualBodiesOverTheLimitAre413() throws Exception {
        MockFilterChain declared = new MockFilterChain();
        assertThat(run(post("/open/listing/v1/validate", new byte[9], true), declared)
                        .getStatus())
                .isEqualTo(413);
        assertThat(declared.getRequest()).isNull();

        MockFilterChain chunked = new MockFilterChain();
        MockHttpServletResponse r = run(post("/mcp", new byte[9], false), chunked);
        assertThat(r.getStatus()).isEqualTo(413);
        assertThat(r.getContentAsString()).contains("COMMON_INVALID_ARGUMENT");
        assertThat(chunked.getRequest()).isNull();
    }

    @Test
    void bodiesWithinTheLimitReachTheHandlerIntact() throws Exception {
        MockFilterChain chain = new MockFilterChain();
        assertThat(run(post("/open/listing/v1/validate", "12345678".getBytes(), false), chain)
                        .getStatus())
                .isEqualTo(200);
        assertThat(new String(chain.getRequest().getInputStream().readAllBytes()))
                .isEqualTo("12345678");
    }

    @Test
    void otherPathsAndExemptPathsAreNotLimited() throws Exception {
        for (String path : List.of("/api/buyer/v1/cart", "/open/uploads")) {
            MockFilterChain chain = new MockFilterChain();
            assertThat(run(post(path, new byte[64], true), chain).getStatus()).isEqualTo(200);
            assertThat(chain.getRequest()).isNotNull();
        }
    }

    @Test
    void readerUsesTheBufferedBody() throws Exception {
        MockFilterChain chain = new MockFilterChain();
        run(post("/open/x", "abc".getBytes(), true), chain);
        try (var reader = chain.getRequest().getReader()) {
            assertThat(reader.readLine()).isEqualTo("abc");
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }
}
