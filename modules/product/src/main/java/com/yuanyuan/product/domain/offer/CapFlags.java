package com.yuanyuan.product.domain.offer;

/**
 * offer.cap_flags 能力位图（商品表结构注释与专题“模型扩展与打标”的 ext_capability_bit）：
 * 0 不可搜索 / 1 不可加购 / 2 不可售 / 3 隐藏价格。运营只能改位 0、位 3（后台“能力设置”，变更 iteration-5 #338）；判定只在这里，展示与执行共用。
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

    /** 只改位 0、位 3，其他位不动。 */
    public static long withCapabilities(long flags, boolean notSearchable, boolean priceHidden) {
        long out = flags & ~(NOT_SEARCHABLE | HIDE_PRICE);
        if (notSearchable) {
            out |= NOT_SEARCHABLE;
        }
        if (priceHidden) {
            out |= HIDE_PRICE;
        }
        return out;
    }

    public static boolean priceHidden(long flags) {
        return has(flags, HIDE_PRICE);
    }

    /** 不可加购：位 1，或不可售（位 2）。 */
    public static boolean addToCartDenied(long flags) {
        return has(flags, NOT_ADDABLE) || has(flags, NOT_SELLABLE);
    }
}
