package com.yuanyuan.fulfillment.domain;

import com.yuanyuan.common.site.SiteContext;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * FTC 邮购规则延迟通知（履约“发货时效承诺与延迟”）的纯判定：
 * <ul>
 *   <li>新预计发货日：仓库 / 采购登记的日期优先；未登记按配送方默认顺延（平台 7 天、商家 5 天，sys_config 可调）</li>
 *   <li>须明确同意（EXPRESS）：二次及以后的延迟、无法给出日期、或新日期超过原承诺 30 天；否则未回复视为同意（DEEMED）</li>
 *   <li>回复截止：发出后 replyWindow（默认 3 天，待律师确认，变更 #50）；须明确同意时截止不晚于新发货日当天结束；
 *       视为同意时不晚于“发出到新发货日当天结束”的中点，否则待回复期间挡住下一次通知，二次通知会迟发（变更 iteration-5 #191）</li>
 *   <li>二次及以后（renewed option，16 CFR 435.2(b)(2)）：截止 = 上一次的发货期限（变更 iteration-5 #170）；通知按 {@link #renewedLead} 提前发出，留出回复时间</li>
 * </ul>
 */
public final class DelayPolicy {

    public static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();
    static final int DEEMED_LIMIT_DAYS = 30;
    /**
     * 二次通知距旧期限不足这个时间（任务停摆）时，改按回复窗口给买家时间，并由调用方告警。
     * 正常运行时最短约 11 小时：新发货日最早是次日（发出到期限至少 24 小时），首次截止在中点（12 小时），截止任务每小时、通知任务每 10 分钟（变更 iteration-5 #191）。
     */
    static final Duration MIN_RENEWED_REPLY = Duration.ofHours(6);

    private DelayPolicy() {}

    public static LocalDate newShipBy(
            LocalDate registered, Instant currentShipBy, int defaultDelayDays, LocalDate today) {
        if (registered != null && registered.isAfter(today)) {
            return registered;
        }
        LocalDate base = LocalDate.ofInstant(currentShipBy, BUSINESS_ZONE);
        if (base.isBefore(today)) {
            base = today;
        }
        return base.plusDays(defaultDelayDays);
    }

    public static boolean consentRequired(int seq, LocalDate newShipBy, Instant promisedShipBy) {
        if (seq > 1 || newShipBy == null) {
            return true;
        }
        LocalDate limit = LocalDate.ofInstant(promisedShipBy, BUSINESS_ZONE).plusDays(DEEMED_LIMIT_DAYS);
        return newShipBy.isAfter(limit);
    }

    public static Instant consentDeadline(
            Instant sentAt, Duration replyWindow, boolean consentRequired, LocalDate newShipBy) {
        Instant byWindow = sentAt.plus(replyWindow);
        if (newShipBy == null) {
            return byWindow;
        }
        Instant end = endOfDay(newShipBy);
        if (!end.isAfter(sentAt)) {
            return byWindow;
        }
        // 视为同意型：中点正是 renewedLead 的上限，保证结算不晚于下一次通知的到期点
        Instant latest = consentRequired
                ? end
                : sentAt.plus(Duration.between(sentAt, end).dividedBy(2));
        return latest.isBefore(byWindow) ? latest : byWindow;
    }

    /**
     * 含二次延迟的回复截止：seq &gt; 1 时截止 = 旧期限 oldShipBy（规则要求在旧的修订发货日到期前取得同意）；
     * 旧期限已过或所剩不足 6 小时属于通知迟发，按回复窗口兜底（见 {@link #renewedNoticeLate}）。
     */
    public static Instant consentDeadline(
            Instant sentAt,
            Duration replyWindow,
            boolean consentRequired,
            LocalDate newShipBy,
            int seq,
            Instant oldShipBy) {
        if (seq > 1 && !renewedNoticeLate(sentAt, oldShipBy)) {
            return oldShipBy;
        }
        return consentDeadline(sentAt, replyWindow, consentRequired, newShipBy);
    }

    /** 二次通知发得太晚：距旧期限不足 {@link #MIN_RENEWED_REPLY}。 */
    public static boolean renewedNoticeLate(Instant sentAt, Instant oldShipBy) {
        return oldShipBy.isBefore(sentAt.plus(MIN_RENEWED_REPLY));
    }

    /**
     * 二次通知的提前量：配置值（默认 3 天），但不超过“上次通知到当前期限”的一半。否则新日期很近时买家刚同意就又收到下一次延迟通知。
     */
    public static Duration renewedLead(Duration configured, Instant lastSentAt, Instant currentShipBy) {
        Duration half = Duration.between(lastSentAt, currentShipBy).dividedBy(2);
        return half.compareTo(configured) < 0 ? half : configured;
    }

    /** 业务日当天结束（站点业务日时区 23:59:59.999）。 */
    public static Instant endOfDay(LocalDate day) {
        return day.plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant().minusMillis(1);
    }
}
