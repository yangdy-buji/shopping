package com.yuanyuan.trade.domain;

import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.trade.api.SaleAttr;
import java.util.List;

/** offer 快照的展示口径（购物车、结算页与订单行快照共用，保证三处标题与规格一致）。 */
public final class OfferDisplay {

    private OfferDisplay() {}

    /** 展示标题：产品标题 + 变体后缀（如颜色 / 尺码），无后缀时只用产品标题。 */
    public static String title(OfferSnapshotView o) {
        return o.titleSuffix() == null || o.titleSuffix().isBlank()
                ? o.title()
                : "%s %s".formatted(o.title(), o.titleSuffix());
    }

    /** 规格值（快照只有维度取值，没有维度名，name 为空串，前端只展示取值；变更 iteration-2 #84）。 */
    public static List<SaleAttr> saleAttrs(OfferSnapshotView o) {
        return o.variantAttrs() == null
                ? List.of()
                : o.variantAttrs().stream()
                        .map(a -> new SaleAttr("", a.value()))
                        .toList();
    }
}
