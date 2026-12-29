package com.yuanyuan.user.application;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.user.infrastructure.RedisRateLimiter;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * 人机验证之前先告诉买家这个手机号能不能用（已注册、未注册、没受邀），免得拖完滑块才知道（cn-#155）。
 *
 * <p>这等于不经验证就能查号码是否注册，所以限次：同一 IP 与全站各有每小时上限（运行参数）。超过后不再提前告诉，
 * 回到“先过人机验证再查”；调用方在验证之后必须照样再查一遍。
 */
@Component
class PhonePrecheck {

    static final String IP_HOURLY_KEY = "user.phone-precheck.ip-hourly-limit";
    static final String SITE_HOURLY_KEY = "user.phone-precheck.site-hourly-limit";
    static final int IP_HOURLY = 10;
    static final int SITE_HOURLY = 200;

    private static final Duration HOUR = Duration.ofHours(1);

    private final RiskGate risk;
    private final RedisRateLimiter limiter;
    private final SysConfig config;

    PhonePrecheck(RiskGate risk, RedisRateLimiter limiter, SysConfig config) {
        this.risk = risk;
        this.limiter = limiter;
        this.config = config;
    }

    /**
     * 还没带人机验证令牌、且本站启用了人机验证时，在限次内先执行检查。不论结果都计次，查到“可用”同样是一次试探。
     *
     * @param check 号码不能用时抛出对应的错误
     */
    void run(String challengeToken, String ip, Runnable check) {
        boolean tokenGiven = challengeToken != null && !challengeToken.isBlank();
        if (tokenGiven || ip == null || !risk.humanCheckEnabled()) {
            return;
        }
        if (limiter.withinLimit("auth:precheck:ip:" + ip, config.getInt(IP_HOURLY_KEY, IP_HOURLY), HOUR)
                && limiter.withinLimit("auth:precheck:site", config.getInt(SITE_HOURLY_KEY, SITE_HOURLY), HOUR)) {
            check.run();
        }
    }
}
