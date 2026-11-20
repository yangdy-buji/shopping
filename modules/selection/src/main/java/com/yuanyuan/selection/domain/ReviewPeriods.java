package com.yuanyuan.selection.domain;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 复盘周期（选品页「上架后复盘」：第 7、14、30 天，之后每 30 天直到下架；平台 SPI 计划 X4，设计变更 platform-spi #662）。
 * D7 / D14 / D30 的统计窗口从上架起算（累计）；Mn（第 n × 30 天）为最近 30 天。到期 = 上架业务日 + 周期天数 ≤ 今天。
 */
public final class ReviewPeriods {

    private ReviewPeriods() {}

    /**
     * @param code D7 / D14 / D30 / M2 / M3 …
     * @param days 周期结束距上架的天数
     * @param windowStartDay 窗口起点距上架的天数（D 类为 0，Mn 为 days − 30）
     */
    public record Period(int seq, String code, int days, int windowStartDay) {
        /** 窗口天数（预期按它折算：预期是 30 天的）。 */
        public int windowDays() {
            return days - windowStartDay;
        }
    }

    /** 第 seq 个周期（从 1 起）：1 → D7，2 → D14，3 → D30，n ≥ 4 → M(n − 2)（第 (n − 2) × 30 天）。 */
    public static Period of(int seq) {
        return switch (seq) {
            case 1 -> new Period(1, "D7", 7, 0);
            case 2 -> new Period(2, "D14", 14, 0);
            case 3 -> new Period(3, "D30", 30, 0);
            default -> {
                if (seq < 1) {
                    throw new IllegalArgumentException("seq");
                }
                int m = seq - 2;
                yield new Period(seq, "M" + m, m * 30, m * 30 - 30);
            }
        };
    }

    /** 已到期且还没有卡片的周期（按先后），最多 {@code max} 个。 */
    public static List<Period> due(LocalDate listedDate, LocalDate today, Set<String> existing, int max) {
        List<Period> out = new ArrayList<>();
        for (int seq = 1; out.size() < max; seq++) {
            Period p = of(seq);
            if (listedDate.plusDays(p.days()).isAfter(today)) {
                break;
            }
            if (!existing.contains(p.code())) {
                out.add(p);
            }
        }
        return out;
    }

    /** 某周期的上一个周期（D7 没有）。 */
    public static Period previous(Period p) {
        return p.seq() <= 1 ? null : of(p.seq() - 1);
    }
}
