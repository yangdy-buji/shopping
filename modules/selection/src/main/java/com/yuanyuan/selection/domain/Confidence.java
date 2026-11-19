package com.yuanyuan.selection.domain;

import java.math.BigDecimal;

/**
 * 置信系数（选品页「综合分模型」：避免单一文章导致的假热点排到前面）：支撑主题的不同来源数 1 个 ×0.7、2 个 ×0.85、3 个及以上 ×1.0；
 * 没有来源（不应出现）按 1 个计。来源数取主题近 7 天关联信号的不同来源（含 YouTube 等只验证的来源在采集时验证出的信号；设计变更 platform-spi #623）。
 */
public final class Confidence {

    private Confidence() {}

    public static BigDecimal factor(int sourceCount) {
        if (sourceCount >= 3) {
            return new BigDecimal("1.00");
        }
        if (sourceCount == 2) {
            return new BigDecimal("0.85");
        }
        return new BigDecimal("0.70");
    }
}
