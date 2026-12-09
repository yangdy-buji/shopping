package com.yuanyuan.common.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.function.IntSupplier;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 请求体上限（传输层）：路径以 {@code prefixes} 之一开头的请求，声明的 Content-Length 超过上限直接 413；没声明或声明不实的，
 * 最多读到上限多一个字节就拒绝，读到的内容放在内存里交给后面（所以上限要小）。{@code exempt} 里的路径（如走 multipart 上限的附件上传）不经过。
 * 用于 B2B（/api/b2b/**，256KB）与开放接口（/open/**、/mcp，sys_config open.max-body-bytes）；全局 review，变更 iteration-5 #855。
 */
public class BodyLimitFilter extends OncePerRequestFilter {

    private final List<String> prefixes;
    private final Set<String> exempt;
    private final IntSupplier maxBytes;
    private final FilterErrors errors;

    public BodyLimitFilter(List<String> prefixes, Set<String> exempt, IntSupplier maxBytes, FilterErrors errors) {
        this.prefixes = List.copyOf(prefixes);
        this.exempt = Set.copyOf(exempt);
        this.maxBytes = maxBytes;
        this.errors = errors;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = RequestPaths.of(request);
        return prefixes.stream().noneMatch(path::startsWith)
                || exempt.contains(path)
                || request.getContentLengthLong() == 0;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        int max = maxBytes.getAsInt();
        if (request.getContentLengthLong() > max) {
            errors.tooLarge(request, response);
            return;
        }
        byte[] body = request.getInputStream().readNBytes(max + 1);
        if (body.length > max) {
            errors.tooLarge(request, response);
            return;
        }
        chain.doFilter(new Buffered(request, body), response);
    }

    private static final class Buffered extends HttpServletRequestWrapper {

        private final ServletInputStream in;

        Buffered(HttpServletRequest request, byte[] body) {
            super(request);
            ByteArrayInputStream bytes = new ByteArrayInputStream(body);
            this.in = new ServletInputStream() {
                @Override
                public int read() {
                    return bytes.read();
                }

                @Override
                public int read(byte[] b, int off, int len) {
                    return bytes.read(b, off, len);
                }

                @Override
                public boolean isFinished() {
                    return bytes.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new IllegalStateException("not supported on a buffered body");
                }
            };
        }

        @Override
        public ServletInputStream getInputStream() {
            return in;
        }

        @Override
        public BufferedReader getReader() {
            String encoding = getCharacterEncoding();
            return new BufferedReader(
                    new InputStreamReader(in, encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding)));
        }
    }
}
