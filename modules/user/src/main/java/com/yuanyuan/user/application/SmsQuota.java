package com.yuanyuan.user.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.infrastructure.RedisRateLimiter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 短信验证码的条数上限（防盗刷，cn-#90）：同一手机号每小时、每天，以及全站每天（站点业务日）。三个上限都是运行参数，改了即时生效。
 * 到了全站上限只停短信，密码登录与微信登录不受影响；到限时记 ERROR 并计指标（告警 shop-sms-daily-cap）。IP 与设备频率由风控 SEND_OTP 负责。
 */
@Component
class SmsQuota {

    static final String PHONE_HOURLY_KEY = "user.sms.phone-hourly-limit";
    static final String PHONE_DAILY_KEY = "user.sms.phone-daily-limit";
    static final String SITE_DAILY_KEY = "user.sms.site-daily-limit";
    static final int PHONE_HOURLY = 5;
    static final int PHONE_DAILY = 10;
    static final int SITE_DAILY = 2000;

    private static final Logger log = LoggerFactory.getLogger(SmsQuota.class);
    private static final Duration HOUR = Duration.ofHours(1);
    private static final Duration DAY = Duration.ofDays(1);

    private final RedisRateLimiter limiter;
    private final SysConfig config;
    private final ObjectProvider<MeterRegistry> meters;
    private final Clock clock;

    SmsQuota(RedisRateLimiter limiter, SysConfig config, ObjectProvider<MeterRegistry> meters, Clock clock) {
        this.limiter = limiter;
        this.config = config;
        this.meters = meters;
        this.clock = clock;
    }

    /** 占用一条；超过任一上限时拒绝。渠道没发出去的也算一条：宁可少发，不让失败重试绕过上限。 */
    void acquire(String phoneHash) {
        String day =
                LocalDate.ofInstant(clock.instant(), SiteContext.businessZone()).toString();
        if (!limiter.withinLimit("sms:h:" + phoneHash, config.getInt(PHONE_HOURLY_KEY, PHONE_HOURLY), HOUR)
                || !limiter.withinLimit(
                        "sms:d:" + day + ":" + phoneHash, config.getInt(PHONE_DAILY_KEY, PHONE_DAILY), DAY)) {
            throw new BizException(UserError.AUTH_SMS_LIMIT);
        }
        int siteLimit = config.getInt(SITE_DAILY_KEY, SITE_DAILY);
        if (!limiter.withinLimit("sms:site:" + day, siteLimit, DAY)) {
            log.error("site daily SMS cap reached, verification SMS suspended until tomorrow: limit={}", siteLimit);
            MeterRegistry registry = meters.getIfAvailable();
            if (registry != null) {
                registry.counter("shop.sms.daily.cap.rejected").increment();
            }
            throw new BizException(UserError.AUTH_SMS_UNAVAILABLE);
        }
    }
}
