package com.yuanyuan.common.model;

/**
 * 增值服务类型的唯一定义（专题“增值服务”）。设计放在商品 api，但商品依赖履约、履约不能反向依赖商品，所以与 FulfillmentType、DeliveryBy 一样下沉到
 * common（变更 iteration-5 #120）。WARRANTY_EXTENSION 二期，不生成工单。
 */
public enum ServiceType {
    DELIVERY_INSTALL,
    INSTALL,
    HAUL_AWAY,
    ASSEMBLY,
    DELIVERY_UPGRADE,
    WARRANTY_EXTENSION;

    /** 下单时在结算页选时段、由服务方到仓提货配送（主商品发货单 ship_mode = PROVIDER_DELIVERY）。 */
    public boolean deliveredByProvider() {
        return this == DELIVERY_INSTALL || this == DELIVERY_UPGRADE;
    }

    /** 不单独上门，与同主商品行的上门工单合并（combined_with）。 */
    public boolean combinedVisit() {
        return this == HAUL_AWAY;
    }

    /** 上门类服务（旧机回收须搭配其中之一）。 */
    public boolean onSite() {
        return this == DELIVERY_INSTALL || this == INSTALL || this == ASSEMBLY || this == DELIVERY_UPGRADE;
    }
}
