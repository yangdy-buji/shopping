package com.yuanyuan.b2b.api;

import java.util.List;
import java.util.Objects;

/** 双语列表（JSON 形如 {"en": […], "zh": […]}）；null 归一为空列表，去掉空白项（快照契约的列表项不能为空）。 */
public record BilingualList(List<String> en, List<String> zh) {

    public static final BilingualList EMPTY = new BilingualList(List.of(), List.of());

    public BilingualList {
        en = clean(en);
        zh = clean(zh);
    }

    private static List<String> clean(List<String> in) {
        return in == null
                ? List.of()
                : in.stream()
                        .filter(Objects::nonNull)
                        .map(String::strip)
                        .filter(s -> !s.isEmpty())
                        .toList();
    }
}
