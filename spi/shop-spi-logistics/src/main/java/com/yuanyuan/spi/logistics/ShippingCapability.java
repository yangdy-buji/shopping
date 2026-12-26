package com.yuanyuan.spi.logistics;

/** 物流能力（名称写进 {@code ProviderDescriptor.capabilities}；与平台 {@code LogisticsCapability} 同值，端口对应由 TCK 校验）。 */
public enum ShippingCapability {
    /** 购买正向面单（面单端口）。 */
    LABEL,
    /** 购买退货面单（面单端口）。 */
    RETURN_LABEL,
    /** 作废面单并申请退费（面单端口）。 */
    VOID,
    /** 轨迹订阅与查询（轨迹端口）。 */
    TRACKING,
    /** 供应商经 webhook 推送轨迹（webhook 端口必备，不另设端口）。 */
    TRACKING_PUSH,
    /** 比价（比价端口）。 */
    RATE,
    /** 地址校验与标准化（地址校验端口）。 */
    ADDRESS,
    /** 交接单 / 预约揽收（交接端口）。 */
    HANDOVER,
    /** 预计送达（预计送达端口，契约 1.4，cn-#126）。 */
    DELIVERY_TIME,
    /** 按运单号查实际运费（实际运费端口，契约 1.4，cn-#126）。 */
    SHIPPING_COST
}
