package com.yuanyuan.fulfillment.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * FTC 邮购规则延迟通知（履约“发货时效承诺与延迟”）的纯判定：
 * <ul>
 *   <li>新预计发货日：仓库 / 采购登记的日期优先；未登记按配送方默认顺延（平台 7 天、商家 5 天，sys_config 可调）</li>
 *   <li>须明确同意（EXPRESS）：二次及以后的延迟、无法给出日期、或新日期超过原承诺 30 天；否则未回复视为同意（DEEMED）</li>
 *   <li>回复截止：发出后 replyWindow（默认 3 天，待律师确认，变更 #50）；须明确同意时截止不晚于新发货日当天结束</li>
 * </ul>
 */
public final class DelayPolicy {

    public static final ZoneId BUSINESS_ZONE = ZoneId.of("America/Los_Angeles");
    static final int DEEMED_LIMIT_DAYS = 30;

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
        if (consentRequired && newShipBy != null) {
            Instant end = endOfDay(newShipBy);
            return end.isBefore(byWindow) && end.isAfter(sentAt) ? end : byWindow;
        }
        return byWindow;
    }

    /** 业务日当天结束（洛杉矶 23:59:59.999）。 */
    public static Instant endOfDay(LocalDate day) {
        return day.plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant().minusMillis(1);
    }
}
