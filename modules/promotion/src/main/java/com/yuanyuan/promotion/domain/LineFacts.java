package com.yuanyuan.promotion.domain;

import java.util.List;

/** 范围匹配用的行事实：后台类目路径（根到叶）与品牌，由营销按 productId 从商品模块补齐（交易只传叶子类目）。 */
public record LineFacts(List<Long> categoryPathIds, Long brandId) {

    public static final LineFacts EMPTY = new LineFacts(List.of(), null);
}
