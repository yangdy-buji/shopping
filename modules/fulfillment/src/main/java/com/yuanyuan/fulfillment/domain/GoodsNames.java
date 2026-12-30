package com.yuanyuan.fulfillment.domain;

import java.util.List;
import java.util.Objects;

/** 面单上的托寄物名称（cn-#162）：第一件商品的标题，过长截断；不止一种商品时加“等 N 种”。 */
public final class GoodsNames {

    /** 标题最多保留的字数：面单托寄物一栏只有一行。 */
    static final int TITLE_MAX = 20;

    private GoodsNames() {}

    /** @return 没有任何标题时为空，由接入包用自己的缺省名称 */
    public static String of(List<String> titles) {
        List<String> names = titles.stream()
                .filter(Objects::nonNull)
                .map(t -> t.replaceAll("[\\s\\p{Cntrl}]+", " ").strip())
                .filter(t -> !t.isEmpty())
                .distinct()
                .toList();
        if (names.isEmpty()) {
            return null;
        }
        String first = names.getFirst();
        if (first.codePointCount(0, first.length()) > TITLE_MAX) {
            first = first.substring(0, first.offsetByCodePoints(0, TITLE_MAX)).strip();
        }
        return names.size() == 1 ? first : first + "等" + names.size() + "种";
    }
}
