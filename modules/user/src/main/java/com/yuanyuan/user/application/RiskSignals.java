package com.yuanyuan.user.application;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.payment.PayFailed;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.events.trade.OrderCreated;
import com.yuanyuan.user.domain.RiskSignalRules;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 上线加固风控信号的数据源（一期收尾 A7，设计变更 iteration-4 #320–#322）：
 * <ul>
 *   <li>未付关单：订阅 OrderClosed（wasPaid = false），按买家记小时桶计数（Redis，保留 25 小时）；</li>
 *   <li>付款失败：订阅 PayFailed（事件只有父单号）——先由 OrderCreated 登记父单 → 买家（Redis，3 天），再按买家计数；</li>
 *   <li>一次性邮箱域名：内置列表 risk/disposable-email-domains.txt + sys_config risk.disposable-domains（逗号分隔追加）。</li>
 * </ul>
 * Redis 故障时计数丢失只影响信号（判定按 ALLOW 降级），不阻断业务。
 */
@Component
class RiskSignals {

    static final String KIND_UNPAID_CLOSE = "uc";
    static final String KIND_PAY_FAIL = "pf";
    static final Duration BUCKET_TTL = Duration.ofHours(25);
    static final Duration PARENT_TTL = Duration.ofDays(3);

    private static final Logger log = LoggerFactory.getLogger(RiskSignals.class);

    private final StringRedisTemplate redis;
    private final ConsumedEventGuard guard;
    private final SysConfig config;
    private final Clock clock;
    private final Set<String> builtinDomains;

    RiskSignals(StringRedisTemplate redis, ConsumedEventGuard guard, SysConfig config, Clock clock) {
        this.redis = redis;
        this.guard = guard;
        this.config = config;
        this.clock = clock;
        this.builtinDomains = loadBuiltin();
    }

    // ---------------------------------------------------------------- 事件

    @ApplicationModuleListener
    void on(OrderCreated e) {
        try {
            redis.opsForValue().set("risk:parent:" + e.bizNo(), String.valueOf(e.userId()), PARENT_TTL);
        } catch (RuntimeException ex) {
            log.warn("risk parent mapping not stored: cause={}", ex.getClass().getSimpleName());
        }
    }

    @ApplicationModuleListener
    void on(OrderClosed e) {
        if (e.wasPaid() || e.userId() <= 0 || !guard.firstTime(e.eventId(), "user.risk.unpaidClose")) {
            return;
        }
        increment(KIND_UNPAID_CLOSE, e.userId());
    }

    @ApplicationModuleListener
    void on(PayFailed e) {
        if (e.offSession() || e.parentOrderNo() == null || !guard.firstTime(e.eventId(), "user.risk.payFail")) {
            return;
        }
        String buyer;
        try {
            buyer = redis.opsForValue().get("risk:parent:" + e.parentOrderNo());
        } catch (RuntimeException ex) {
            return;
        }
        if (buyer != null && buyer.matches("\\d{1,19}")) {
            increment(KIND_PAY_FAIL, Long.parseLong(buyer));
        }
    }

    // ---------------------------------------------------------------- 读取

    /** 近 24 小时计数（24 个小时桶求和）。 */
    long last24h(String kind, long buyerId) {
        long hour = clock.millis() / 3_600_000L;
        List<String> keys = new ArrayList<>(24);
        for (int i = 0; i < 24; i++) {
            keys.add(key(kind, buyerId, hour - i));
        }
        List<String> values = redis.opsForValue().multiGet(keys);
        long sum = 0;
        if (values != null) {
            for (String v : values) {
                if (v != null) {
                    sum += Long.parseLong(v);
                }
            }
        }
        return sum;
    }

    /** 信号阈值（sys_config risk.signal.*，热调）。 */
    int threshold(String key, int def) {
        return config.getInt(key, def);
    }

    boolean disposable(String email) {
        if (email == null) {
            return false;
        }
        Set<String> domains = new HashSet<>(builtinDomains);
        for (String d : config.getString("risk.disposable-domains", "").split(",")) {
            String t = d.trim().toLowerCase(Locale.ROOT);
            if (!t.isEmpty()) {
                domains.add(t);
            }
        }
        return RiskSignalRules.disposable(email, domains);
    }

    void increment(String kind, long buyerId) {
        String k = key(kind, buyerId, clock.millis() / 3_600_000L);
        try {
            Long n = redis.opsForValue().increment(k);
            if (n != null && n == 1L) {
                redis.expire(k, BUCKET_TTL);
            }
        } catch (RuntimeException ex) {
            log.warn(
                    "risk signal not counted: kind={} cause={}",
                    kind,
                    ex.getClass().getSimpleName());
        }
    }

    private static String key(String kind, long buyerId, long hour) {
        return "risk:sig:" + kind + ":" + buyerId + ":" + hour;
    }

    static Set<String> loadBuiltin() {
        Set<String> out = new HashSet<>();
        try (InputStream in = RiskSignals.class.getResourceAsStream("/risk/disposable-email-domains.txt")) {
            if (in == null) {
                return out;
            }
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                String t = line.trim().toLowerCase(Locale.ROOT);
                if (!t.isEmpty() && !t.startsWith("#")) {
                    out.add(t);
                }
            }
        } catch (IOException e) {
            log.warn("disposable domain list not loaded: {}", e.getClass().getSimpleName());
        }
        return Set.copyOf(out);
    }
}
