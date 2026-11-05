package com.yuanyuan.product.domain.offer;

/**
 * offer.cap_flags 能力位图（商品表结构注释与专题“模型扩展与打标”的 ext_capability_bit）：
 * 0 不可搜索 / 1 不可加购 / 2 不可售 / 3 隐藏价格。位图由标签物化（EntityTagService，变更 iteration-5 #352）；判定只在这里，展示与执行共用。
 */
public final class CapFlags {

    public static final long NOT_SEARCHABLE = 1L;
    public static final long NOT_ADDABLE = 1L << 1;
    public static final long NOT_SELLABLE = 1L << 2;
    public static final long HIDE_PRICE = 1L << 3;

    private CapFlags() {}

    public static boolean has(long flags, long bit) {
        return (flags & bit) != 0;
    }

    public static boolean priceHidden(long flags) {
        return has(flags, HIDE_PRICE);
    }

    /** 不可加购：位 1，或不可售（位 2）。 */
    public static boolean addToCartDenied(long flags) {
        return has(flags, NOT_ADDABLE) || has(flags, NOT_SELLABLE);
    }
}
