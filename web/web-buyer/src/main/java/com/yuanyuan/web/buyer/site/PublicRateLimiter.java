package com.yuanyuan.web.buyer.site;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.crypto.Hashes;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 公开（免登录）写接口的限频（一期收尾 A4，设计变更 iteration-4 #303）：Redis 固定窗口，按 IP 与访客 id / 邮箱哈希两个维度分别计数，
 * 超限抛 COMMON_RATE_LIMITED（429 + Retry-After，与风控 RISK_CHALLENGE_REQUIRED 同一口径）。阈值在 sys_config（键见各常量），
 * Redis 不可用时放行（记日志），不因限频组件故障阻断隐私退出与联系表单。键中的维度值一律取哈希，不落明文 IP / 邮箱。
 */
@Component
public class PublicRateLimiter {

    /** 隐私同意回写（POST /privacy/consents）：每 IP 每分钟、每访客每分钟。 */
    public static final Scene CONSENT = new Scene(
            "consent", Duration.ofMinutes(1), "web.rate.consent.per-ip", 60, "web.rate.consent.per-subject", 20);
    /** 隐私权利请求（POST /privacy/requests）：每 IP 每小时、每访客 / 账号每小时。 */
    public static final Scene PRIVACY_REQUEST = new Scene(
            "privacy-request",
            Duration.ofHours(1),
            "web.rate.privacy-request.per-ip",
            20,
            "web.rate.privacy-request.per-subject",
            5);
    /** 游客联系表单（POST /cs/contact）：每 IP 每小时、每邮箱每小时。 */
    public static final Scene CONTACT =
            new Scene("contact", Duration.ofHours(1), "web.rate.contact.per-ip", 10, "web.rate.contact.per-subject", 3);

    /** 公开举报与侵权通知表单（POST /cs/reports，迭代 5 切片 5D）：每 IP 每小时、每邮箱 / 账号每小时。 */
    public static final Scene REPORT =
            new Scene("report", Duration.ofHours(1), "web.rate.report.per-ip", 10, "web.rate.report.per-subject", 5);

    /** FTC 延迟通知邮件链接（/delay-responses，迭代 6 切片 6C）：每 IP 每小时、每令牌每小时。 */
    public static final Scene DELAY_LINK = new Scene(
            "delay-link",
            Duration.ofHours(1),
            "web.rate.delay-link.per-ip",
            120,
            "web.rate.delay-link.per-subject",
            30);

    /** 落地触点（POST /analytics/touchpoints，平台 SPI K1）：正常由买家站服务端转发（买家站容器共用 IP 桶，阈值高），每 IP、每访客每分钟。 */
    public static final Scene TOUCHPOINT = new Scene(
            "touchpoint",
            Duration.ofMinutes(1),
            "web.rate.touchpoint.per-ip",
            6000,
            "web.rate.touchpoint.per-subject",
            30);

    /**
     * 第三方登录发起与微信换码（GET /auth/{provider}/authorize、GET /auth/wechat/authorize、POST /auth/wechat/login；全局 review 2026-12-19
     * S-06）：发起每次往 Redis 写一条 10 分钟的 state，换码每次调微信接口、消耗上游配额，原先没有应用层限频。只按 IP（每分钟），
     * 缺省放得宽——手机网络多人共用出口 IP；微信内支付用的静默授权（/auth/wechat/payer）不限，免得挡住付款。
     */
    public static final Scene AUTH_START = new Scene(
            "auth-start",
            Duration.ofMinutes(1),
            "web.rate.auth-start.per-ip",
            120,
            "web.rate.auth-start.per-subject",
            120);

    /** 扫包裹标签自助取件（/pickups/{token}，cn-#144）：每 IP（门店 Wi-Fi 共用出口）、每账号每分钟。 */
    public static final Scene PICKUP_SCAN = new Scene(
            "pickup-scan",
            Duration.ofMinutes(1),
            "web.rate.pickup-scan.per-ip",
            120,
            "web.rate.pickup-scan.per-subject",
            20);

    /** 查骑手电话（/orders/{orderNo}/rider，cn-#170）：每次都向配送公司现查，每 IP、每账号每分钟。 */
    public static final Scene ORDER_RIDER = new Scene(
            "order-rider",
            Duration.ofMinutes(1),
            "web.rate.order-rider.per-ip",
            120,
            "web.rate.order-rider.per-subject",
            10);

    /** 群选页计打开次数（/group-sales/{code}/opens，cn-#168）：只按 IP，手机网络多人共用出口，放宽。 */
    public static final Scene GROUP_SALE_OPEN = new Scene(
            "group-sale-open",
            Duration.ofMinutes(1),
            "web.rate.group-sale-open.per-ip",
            120,
            "web.rate.group-sale-open.per-subject",
            120);

    private static final Logger log = LoggerFactory.getLogger(PublicRateLimiter.class);

    private final StringRedisTemplate redis;
    private final SysConfig config;
    private final Clock clock;

    public PublicRateLimiter(StringRedisTemplate redis, SysConfig config, Clock clock) {
        this.redis = redis;
        this.config = config;
        this.clock = clock;
    }

    /**
     * 计一次并校验；ip 与 subject 为空的维度跳过。
     *
     * @param subject 访客 id、账号 id 或规范化邮箱（取哈希后入键）
     */
    public void check(Scene scene, String ip, String subject) {
        long windowSeconds = scene.window().toSeconds();
        long nowSeconds = clock.instant().getEpochSecond();
        long bucket = nowSeconds / windowSeconds;
        long retry = Math.max(1, windowSeconds - nowSeconds % windowSeconds);
        if (ip != null && !ip.isBlank()) {
            count(scene, "ip", ip, bucket, config.getInt(scene.ipLimitKey(), scene.ipLimit()), retry);
        }
        if (subject != null && !subject.isBlank()) {
            count(scene, "s", subject, bucket, config.getInt(scene.subjectLimitKey(), scene.subjectLimit()), retry);
        }
    }

    private void count(Scene scene, String dim, String value, long bucket, int limit, long retry) {
        String key = "web:rl:" + scene.name() + ":" + dim + ":"
                + Hashes.sha256Hex(value).substring(0, 32) + ":" + bucket;
        Long n;
        try {
            n = redis.opsForValue().increment(key);
            if (n != null && n == 1L) {
                redis.expire(key, scene.window().plusSeconds(60));
            }
        } catch (RuntimeException e) {
            log.warn(
                    "public rate limiter unavailable: scene={} cause={}",
                    scene.name(),
                    e.getClass().getSimpleName());
            return;
        }
        if (n != null && n > limit) {
            throw new BizException(
                    CommonError.COMMON_RATE_LIMITED,
                    CommonError.COMMON_RATE_LIMITED.defaultMessage(),
                    Map.of("retryAfterSeconds", retry));
        }
    }

    public record Scene(
            String name, Duration window, String ipLimitKey, int ipLimit, String subjectLimitKey, int subjectLimit) {}
}
