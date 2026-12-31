package com.yuanyuan.fulfillment.application;

import com.yuanyuan.common.config.SysConfig;
import java.time.Duration;
import java.time.Instant;

/**
 * 中国站的发货期限（用户 2026-12-31，cn-#166）：付款后 48 小时内发货，周末与节假日也算。微信小程序的实物电商规范对没有特殊约定的普通商品要求 48 小时，
 * 超时会警告，连续三天不改可能暂停交易。小时数可用 sys_config 的 {@value #HOURS_CONFIG} 调整；只在中国站使用，美国站仍按 FTC 规则。
 */
final class ChinaShipDeadline {

    static final String HOURS_CONFIG = "fulfillment.cn.ship-within-hours";
    static final int DEFAULT_HOURS = 48;

    private ChinaShipDeadline() {}

    static int hours(SysConfig config) {
        return config.getInt(HOURS_CONFIG, DEFAULT_HOURS);
    }

    /** 期限取承诺时间与“付款后 N 小时”里较早的。 */
    static Instant cap(Instant promised, Instant paidAt, int hours) {
        Instant limit = paidAt.plus(Duration.ofHours(hours));
        return promised.isAfter(limit) ? limit : promised;
    }
}
