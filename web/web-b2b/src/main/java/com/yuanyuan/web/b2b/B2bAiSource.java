package com.yuanyuan.web.b2b;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** AI 轮数按来源计的 IP：只认边缘转来的；没有就不计（只剩会话与访客上限），站点转发头出问题时要看得到，告警 10 分钟一条。 */
@Component
class B2bAiSource {

    private static final Logger log = LoggerFactory.getLogger(B2bAiSource.class);
    private static final Duration WARN_EVERY = Duration.ofMinutes(10);

    private final AtomicLong warnedAt = new AtomicLong();

    /** 取不到可信的为 null。 */
    String ip(HttpServletRequest request) {
        Optional<String> ip = EdgeClient.trustedIp(request);
        if (ip.isEmpty()) {
            long now = System.nanoTime();
            long last = warnedAt.get();
            if ((last == 0 || now - last >= WARN_EVERY.toNanos()) && warnedAt.compareAndSet(last, now)) {
                log.warn(
                        "CHAT_AI_SOURCE_UNKNOWN: no trusted {} header, AI turns are not limited by address",
                        EdgeClient.HEADER);
            }
        }
        return ip.orElse(null);
    }
}
