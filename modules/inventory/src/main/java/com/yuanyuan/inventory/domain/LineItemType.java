package com.yuanyuan.inventory.domain;

/**
 * 预占 / 分配行的商品类型（order_allocation.item_type 与 StockApi 契约仍以字符串收发，在这里统一转换）：
 * GOODS 主商品、GIFT 赠品（缺货不阻断下单，只返回 giftShortages）、SERVICE 服务类（不建库存行，预占直接拒绝）。
 */
public enum LineItemType {
    GOODS,
    GIFT,
    SERVICE;

    public static LineItemType of(boolean gift) {
        return gift ? GIFT : GOODS;
    }

    /** 契约字符串是否为该类型（大小写敏感，与库存行一致）。 */
    public boolean is(String value) {
        return name().equals(value);
    }
}
