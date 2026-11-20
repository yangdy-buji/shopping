package com.yuanyuan.spi.publish;

import com.yuanyuan.common.Money;
import java.util.Objects;

/**
 * 发布的费用模型（引流页「配额与成本护栏」）：按篇计费（X 普通帖约 $0.015、带链接约 $0.20）与订阅费分开；订阅制聚合服务按篇为 0。
 *
 * @param perPost 每篇
 * @param perPostWithLink 带链接的每篇（为空同 perPost）
 */
public record CostModel(Money perPost, Money perPostWithLink) {

    public CostModel {
        Objects.requireNonNull(perPost, "perPost");
        perPostWithLink = perPostWithLink == null ? perPost : perPostWithLink;
    }

    /** 订阅制、按篇不计费。 */
    public static CostModel subscription() {
        return new CostModel(Money.usd("0.00"), null);
    }

    public Money costOf(boolean withLink) {
        return withLink ? perPostWithLink : perPost;
    }
}
