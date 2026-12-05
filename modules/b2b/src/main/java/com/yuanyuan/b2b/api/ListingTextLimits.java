package com.yuanyuan.b2b.api;

/** 展示内容各字段的长度上限：后台保存校验（web-admin 的 B2bListingContent）与 AI 翻译草稿的输出检查共用这一处，草稿一定能原样保存。 */
public final class ListingTextLimits {

    public static final int TITLE = 120;
    public static final int SHORT = 240;
    public static final int DESCRIPTION = 4000;
    public static final int BADGE = 60;
    /** 每种语言最多几条。 */
    public static final int LIST_ITEMS = 12;
    /** 列表每条与规格每格的长度。 */
    public static final int LIST_ITEM = 160;

    public static final int USE_CASES = 1000;
    public static final int CUSTOMIZATION = 1000;
    public static final int MOQ = 160;
    public static final int SAMPLE = 160;
    public static final int LEAD_TIME = 160;
    public static final int DOCUMENTS = 500;
    public static final int SPEC_ROWS = 30;
    /** 成分表（每种语言）。 */
    public static final int INGREDIENTS = 4000;
    /** 可选款式最多几款；款名每种语言最长 {@link #LIST_ITEM}。 */
    public static final int VARIANTS = 30;
    /** 详情长图最多几张。 */
    public static final int DETAIL_IMAGES = 20;

    private ListingTextLimits() {}
}
