package com.yuanyuan.common.web;

import io.opentelemetry.api.trace.Span;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 请求编号（小程序审计 S2，cn-#58）：没有 OpenTelemetry 链路时（如 m6 未挂 Java Agent），错误体的 traceId 为空，买家反馈问题时无从查日志。
 * 这里给每个请求一个编号：有有效 Span 用它的 traceId；否则用上游传来的 {@code X-Request-Id}（只收 8–64 位字母数字与短横线，防日志注入），
 * 都没有就生成 32 位十六进制。写进线程 MDC {@code trace_id}（{@link GlobalExceptionHandler#traceId()} 与日志共用），并在响应头回写
 * {@code X-Request-Id}。请求结束清掉，线程复用不串号。
 */
public class RequestIdFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Request-Id";
    static final String MDC_KEY = "trace_id";
    private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9-]{8,64}");
    private static final SecureRandom RANDOM = new SecureRandom();

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String id = requestId(request.getHeader(HEADER));
        boolean put = MDC.get(MDC_KEY) == null;
        if (put) {
            MDC.put(MDC_KEY, id);
        }
        response.setHeader(HEADER, id);
        try {
            chain.doFilter(request, response);
        } finally {
            if (put) {
                MDC.remove(MDC_KEY);
            }
        }
    }

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    static String requestId(String inbound) {
        var ctx = Span.current().getSpanContext();
        if (ctx.isValid()) {
            return ctx.getTraceId();
        }
        if (inbound != null && SAFE.matcher(inbound).matches()) {
            return inbound;
        }
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }
}
