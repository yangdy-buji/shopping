package com.yuanyuan.cs.domain;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/**
 * 工单结案码（cs_case.resolution_code，库里存枚举名；设计 §2）。坐席结案可选任一；外部工具关闭会话记 ANSWERED，
 * 买家撤回记 WITHDRAWN，等待买家 7 天无回复自动关闭记 NO_RESPONSE，坐席直接关闭未结案的工单记 DUPLICATE。
 */
public enum ResolutionCode {
    ANSWERED,
    ORDER_CHANGED,
    VIA_AFTERSALE,
    COMPENSATED,
    /** 投诉或举报处置为下架、侵权通知维持下架（迭代 5 切片 5D）。 */
    TAKEN_DOWN,
    /** 侵权通知反通知后恢复、举报经判定后恢复（迭代 5 切片 5D）。 */
    RESTORED,
    REJECTED,
    DUPLICATE,
    NO_RESPONSE,
    WITHDRAWN;

    /** 忽略大小写与首尾空白；未知值为空。 */
    public static Optional<ResolutionCode> parse(String value) {
        if (value == null) {
            return Optional.empty();
        }
        String v = value.trim().toUpperCase(Locale.ROOT);
        return Arrays.stream(values()).filter(x -> x.name().equals(v)).findFirst();
    }
}
