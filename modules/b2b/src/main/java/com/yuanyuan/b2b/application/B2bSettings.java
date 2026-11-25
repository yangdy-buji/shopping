package com.yuanyuan.b2b.application;

import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * B2B 的开关与参数：feature_flag {@code b2b.site-publish}（默认关）；sys_config {@code b2b.publish.debounce-seconds}（300）、
 * {@code b2b.publish.live-timeout-seconds}（900）、{@code b2b.listing.blocked-terms}（换行分隔的违禁词）。
 */
@Component
public class B2bSettings {

    private static final Logger log = LoggerFactory.getLogger(B2bSettings.class);

    public static final String PUBLISH_FLAG = "b2b.site-publish";
    /** agent 的内容红线开关（默认关）；打开后发布判定在违禁词之外再过 ContentGuardApi。 */
    public static final String CONTENT_GUARD_FLAG = "agent.content-guard";

    private static final String DEFAULT_REPLY_TO = "partners@voyageseekllc.com";
    private static final Pattern BARE_EMAIL = Pattern.compile(
            "(?=.{1,254}$)[A-Za-z0-9._%+\\-]{1,64}@(?:[A-Za-z0-9](?:[A-Za-z0-9\\-]{0,61}[A-Za-z0-9])?\\.)+[A-Za-z]{2,63}");

    public static final String BLOCKED_TERMS_KEY = "b2b.listing.blocked-terms";

    private static final int RETENTION_MONTHS = 24;

    private final FeatureFlags flags;
    private final SysConfig config;

    B2bSettings(FeatureFlags flags, SysConfig config) {
        this.flags = flags;
        this.config = config;
    }

    public boolean publishEnabled() {
        return flags.isOn(PUBLISH_FLAG);
    }

    public boolean contentGuardEnabled() {
        return flags.isOn(CONTENT_GUARD_FLAG);
    }

    /** 去抖秒数（缺省 300，最小 0）。 */
    public int debounceSeconds() {
        return Math.max(0, safeInt("b2b.publish.debounce-seconds", 300));
    }

    /** 等待站点确认上线的最长秒数（缺省 900，最小 1）。 */
    public int liveTimeoutSeconds() {
        return Math.max(1, safeInt("b2b.publish.live-timeout-seconds", 900));
    }

    /** 违禁词表：sys_config 里按换行分隔，去掉空行与首尾空白。 */
    public List<String> blockedTerms() {
        String raw = config.getString(BLOCKED_TERMS_KEY, "");
        List<String> terms = new ArrayList<>();
        if (raw == null) {
            return terms;
        }
        for (String line : raw.split("\\R")) {
            String t = line.strip();
            if (!t.isEmpty()) {
                terms.add(t);
            }
        }
        return terms;
    }

    /** 单个附件的大小上限（字节）。 */
    public int uploadMaxBytes() {
        return Math.max(1, safeInt("b2b.upload.max-bytes", 10485760));
    }

    /** 一次询盘的附件个数上限。 */
    public int uploadMaxFiles() {
        return Math.max(0, safeInt("b2b.upload.max-files", 5));
    }

    /** 发给采购商的邮件的回信地址；配得不合法用默认值（发信侧会拒绝，令牌就白签了）。 */
    public String replyTo() {
        String v =
                config.getString("b2b.reply-to", "partners@voyageseekllc.com").strip();
        if (!BARE_EMAIL.matcher(v).matches()) {
            log.warn("b2b.reply-to 不是单个邮箱，用默认值");
            return DEFAULT_REPLY_TO;
        }
        return v;
    }

    /** 新商机首次跟进的内部时限（小时，缺省 4，最小 1）。 */
    public int firstFollowHours() {
        return Math.max(1, safeInt("b2b.first-follow-hours", 4));
    }

    /** 联系方式与询盘内容的留存月数；匿名化不可逆，小于 12 或大于 120 当作误配，按 24。 */
    public int retentionMonths() {
        int months = safeInt("b2b.retention-months", RETENTION_MONTHS);
        if (months < 12 || months > 120) {
            log.warn("b2b.retention-months={} 超出 12–120，按 {}", months, RETENTION_MONTHS);
            return RETENTION_MONTHS;
        }
        return months;
    }

    private int safeInt(String key, int def) {
        try {
            return config.getInt(key, def);
        } catch (NumberFormatException e) {
            log.warn("{} 不是整数，按 {}", key, def);
            return def;
        }
    }
}
