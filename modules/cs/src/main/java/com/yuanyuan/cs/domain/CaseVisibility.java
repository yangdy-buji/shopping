package com.yuanyuan.cs.domain;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/**
 * 时间线条目的可见范围（case_event.visible_to，库里存枚举名；设计 §3.1）：INTERNAL / SELLER 为内部备注，
 * REQUESTER / ALL 对请求方可见（坐席回复记首次响应并发 CaseReplied）。买家详情只展示对请求方可见的条目。
 */
public enum CaseVisibility {
    INTERNAL,
    REQUESTER,
    SELLER,
    ALL;

    public boolean visibleToRequester() {
        return this == REQUESTER || this == ALL;
    }

    public static boolean visibleToRequester(String stored) {
        return parse(stored).map(CaseVisibility::visibleToRequester).orElse(false);
    }

    /** 忽略大小写与首尾空白；未知值为空。 */
    public static Optional<CaseVisibility> parse(String value) {
        if (value == null) {
            return Optional.empty();
        }
        String v = value.trim().toUpperCase(Locale.ROOT);
        return Arrays.stream(values()).filter(x -> x.name().equals(v)).findFirst();
    }
}
