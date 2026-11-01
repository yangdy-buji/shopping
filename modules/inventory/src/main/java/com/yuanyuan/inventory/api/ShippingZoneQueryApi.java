package com.yuanyuan.inventory.api;

/**
 * 运费分区与邮编所属州（只读；迭代 2 切片 1 追加，变更 #43）。shipping_zone、zip3_region 归库存模块，履约 estimateDelivery
 * 按“承运服务 × 运费分区”查时效（履约与物流“详细设计”：分区由库存服务的 shipping_zone 算出）、calculateFreight 缺州时由邮编推导，
 * 都经本接口读取，不直接读库存的表。
 */
public interface ShippingZoneQueryApi {

    /**
     * 发货邮编到收货邮编的运费分区（1–9）：先查 shipping_zone（邮编前 3 位）；查不到按两地所属州的中心点距离退化估算；
     * 无法判断返回 9。
     */
    int zone(String originZip, String destZip);

    /** 邮编所属州（zip3_region）；未知返回 null。 */
    String stateOfZip(String zip);
}
