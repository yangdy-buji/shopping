package com.yuanyuan.spi.logistics;

/** 平台按调用下发给物流包的参数键（{@code CallContext.settings()}）。 */
public final class ShippingSettings {

    /**
     * 承运商码映射（JSON 对象：标准码 → 供应商码，如 {@code {"USPS":"USPS","FEDEX":"FedEx"}}）。平台从 {@code carrier_mapping} 表按提供方取出、
     * 缓存后放进每次调用的参数；包据此双向映射，未登记的码：发出时原样，收到时转大写。
     */
    public static final String CARRIER_MAPPING = "carrier-mapping";

    private ShippingSettings() {}
}
