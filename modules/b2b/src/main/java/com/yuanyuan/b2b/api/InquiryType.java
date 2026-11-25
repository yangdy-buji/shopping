package com.yuanyuan.b2b.api;

/** 询盘类型（稳定编码，不存展示文字）。供应商或品牌合作、其他进 OTHER 队列，不计入销售漏斗。 */
public enum InquiryType {
    WHOLESALE(true),
    CUSTOM_OEM(true),
    RETAIL_CHANNEL(true),
    DISTRIBUTION(true),
    SUPPLIER_BRAND(false),
    OTHER(false);

    private final boolean sales;

    InquiryType(boolean sales) {
        this.sales = sales;
    }

    public OpportunityQueue queue() {
        return sales ? OpportunityQueue.SALES : OpportunityQueue.OTHER;
    }
}
