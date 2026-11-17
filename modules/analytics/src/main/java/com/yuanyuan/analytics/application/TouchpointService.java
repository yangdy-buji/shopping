package com.yuanyuan.analytics.application;

import com.yuanyuan.analytics.api.TouchpointApi;
import com.yuanyuan.analytics.domain.ShortLinks;
import com.yuanyuan.analytics.domain.SourceClassifier;
import com.yuanyuan.analytics.infrastructure.AnalyticsRepository;
import com.yuanyuan.analytics.infrastructure.AnalyticsRepository.TouchpointRow;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.id.IdGenerator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 触点采集与登录合并（引流页「来源归因」3；平台 SPI 计划 K1 步骤 3、4、5、7）。
 * 顺序：开关 → 匿名 id 格式 → 同意（退出制）→ 来源归类（站内跳转不记）→ 30 分钟同源去重（Redis，不可用时照记）→ 写表。
 */
@Service
class TouchpointService implements TouchpointApi {

    static final String FLAG = "analytics.touchpoint";
    private static final Logger log = LoggerFactory.getLogger(TouchpointService.class);
    private static final Pattern ANON_ID = Pattern.compile("^[A-Za-z0-9_-]{16,40}$");
    private static final Set<String> LANDING = Set.of("HOME", "PRODUCT", "CATEGORY", "CAMPAIGN", "OTHER");
    /** 允许的时钟偏差：买家站传入的时间晚于服务端当前时间或早于 1 小时的按服务端时间记。 */
    private static final Duration SKEW = Duration.ofHours(1);

    private final AnalyticsRepository repo;
    private final TrackingConsent consent;
    private final AnalyticsSettings settings;
    private final FeatureFlags flags;
    private final SysConfig config;
    private final StringRedisTemplate redis;
    private final IdGenerator ids;
    private final ShortLinkService links;
    private final Clock clock;

    TouchpointService(
            AnalyticsRepository repo,
            TrackingConsent consent,
            AnalyticsSettings settings,
            FeatureFlags flags,
            SysConfig config,
            StringRedisTemplate redis,
            IdGenerator ids,
            ShortLinkService links,
            Clock clock) {
        this.repo = repo;
        this.consent = consent;
        this.settings = settings;
        this.flags = flags;
        this.config = config;
        this.redis = redis;
        this.ids = ids;
        this.links = links;
        this.clock = clock;
    }

    static boolean validAnonId(String anonId) {
        return anonId != null && ANON_ID.matcher(anonId).matches();
    }

    @Override
    @Transactional
    public RecordResult record(RecordTouchpointCommand cmd) {
        if (!flags.isOn(FLAG) || cmd == null || !validAnonId(cmd.anonId())) {
            return RecordResult.OFF;
        }
        if (!consent.firstPartyAllowed(cmd.anonId(), cmd.userId(), cmd.gpc())) {
            return RecordResult.OFF;
        }
        SourceClassifier.Source s = SourceClassifier.classify(
                new SourceClassifier.Input(
                        cmd.utmSource(), cmd.utmMedium(), cmd.utmCampaign(), cmd.utmContent(), cmd.referrerHost()),
                settings.siteHosts());
        if (s.internal() || !firstInWindow(cmd.anonId(), s)) {
            return new RecordResult(true, false);
        }
        Instant now = clock.instant();
        Instant at = cmd.occurredAt() == null
                        || cmd.occurredAt().isAfter(now)
                        || cmd.occurredAt().isBefore(now.minus(SKEW))
                ? now
                : cmd.occurredAt();
        Long userId = cmd.userId() != null
                ? cmd.userId()
                : repo.mergedUserOf(cmd.anonId()).orElse(null);
        repo.insertTouchpoint(
                new TouchpointRow(
                        ids.nextId(),
                        cmd.anonId(),
                        userId,
                        utc(at),
                        s.source(),
                        s.medium(),
                        s.campaign(),
                        s.content(),
                        shortLinkId(cmd.utmId()),
                        s.referrerHost(),
                        landing(cmd.landingType()),
                        s.direct()),
                utc(now));
        return new RecordResult(true, true);
    }

    @Override
    @Transactional
    public int mergeToUser(String anonId, long userId) {
        if (!flags.isOn(FLAG) || !validAnonId(anonId) || userId <= 0) {
            return 0;
        }
        return repo.mergeToUser(anonId, userId);
    }

    /** 同一访客同一来源（source / medium / campaign / content）在去重窗口内只记一次。Redis 不可用时不去重（宁可多记，不丢触点）。 */
    private boolean firstInWindow(String anonId, SourceClassifier.Source s) {
        Duration ttl = config.getDuration("analytics.touchpoint.dedup", Duration.ofMinutes(30));
        if (ttl.isZero() || ttl.isNegative()) {
            return true;
        }
        String hash = Hashes.sha256Hex(
                        String.join("|", nz(s.source()), nz(s.medium()), nz(s.campaign()), nz(s.content())))
                .substring(0, 16);
        try {
            Boolean first = redis.opsForValue().setIfAbsent("ana:tp:" + anonId + ":" + hash, "1", ttl);
            return !Boolean.FALSE.equals(first);
        } catch (RuntimeException e) {
            log.warn(
                    "touchpoint dedup skipped, redis unavailable: {}",
                    e.getClass().getSimpleName());
            return true;
        }
    }

    private Long shortLinkId(String utmId) {
        if (utmId == null) {
            return null;
        }
        String v = utmId.strip();
        if (!v.toLowerCase(Locale.ROOT).startsWith("sl_")) {
            return null;
        }
        String code = v.substring(3);
        return ShortLinks.validCode(code) ? links.idOf(code).orElse(null) : null;
    }

    private static String landing(String t) {
        String v = t == null ? "" : t.strip().toUpperCase(Locale.ROOT);
        return LANDING.contains(v) ? v : "OTHER";
    }

    private static String nz(String v) {
        return v == null ? "" : v;
    }

    static LocalDateTime utc(Instant i) {
        return LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }
}
