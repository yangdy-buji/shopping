package com.yuanyuan.b2b.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 产品的内部贸易信息（b2b-#44）：EXW 底价、交货条件、起订量与规格表原始行。只给有 {@code b2b:cost} 的员工（web-admin 判权限）；
 * 不进展示内容、站点快照、AI 知识与 web-b2b。报价单行低于底价时只给“低于底价”的提示（{@link QuoteAdminApi.QuoteLineView#belowFloor}），不给数值。
 */
public interface ProductTradeAdminApi {

    /** 展示商品关联的每个产品一行（没有记录的产品各字段为空、version 为 null），顺序同关联产品。展示商品不存在 B2B_NOT_FOUND。 */
    List<ProductTradeView> ofListing(long listingId);

    /**
     * 改底价、币种、交货条件、起订量（原始行与来源只由导入写）。version 为 null = 新建（已有记录 B2B_CONFLICT），否则乐观锁。
     * floorPrice 与 currency 要么都有要么都空；币种为三位 ISO 代码，底价 ≥ 0 两位小数；产品须属于某个展示商品，否则 B2B_NOT_FOUND。
     */
    void save(SaveProductTradeCommand cmd);

    /**
     * @param raw 规格表原始行（表头 → 取值）
     * @param version 乐观锁；null = 还没有记录
     */
    record ProductTradeView(
            long productId,
            String productTitle,
            String gtin,
            BigDecimal floorPrice,
            String currency,
            String incoterm,
            Integer moqQty,
            String sourceRef,
            Map<String, String> raw,
            Integer version,
            Instant updatedAt) {}

    record SaveProductTradeCommand(
            long productId,
            Integer version,
            BigDecimal floorPrice,
            String currency,
            String incoterm,
            Integer moqQty,
            long operatorId) {}

    /** 导入写入的一整条（含原始行）。 */
    record ImportedTrade(
            String sourceKey,
            BigDecimal floorPrice,
            String currency,
            String incoterm,
            Integer moqQty,
            String sourceRef,
            Map<String, String> raw) {}

    /** 只读查询用：某展示商品的底价是否高于给定单价（同币种的产品里取最低底价）。 */
    static boolean below(List<BigDecimal> floors, BigDecimal unitPrice) {
        return unitPrice != null
                && floors.stream()
                        .filter(java.util.Objects::nonNull)
                        .min(BigDecimal::compareTo)
                        .map(min -> unitPrice.compareTo(min) < 0)
                        .orElse(false);
    }
}
