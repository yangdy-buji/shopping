package com.yuanyuan.spi.logistics;

import com.yuanyuan.common.Money;

/**
 * @param signature 需要签收
 * @param insuranceAmount 保价金额，不保价为空
 * @param hazmatClass 平台危险品等级（如 {@code LITHIUM_ION_CONTAINED}），无为空
 * @param poBox 收件地址是 PO Box
 * @param labelRemark 面单备注（包按承运商限长截断）
 * @param courierPickup 下单时通知快递员上门取件（契约 1.3，cn-#119）；不支持的包忽略
 * @param goodsName 面单上的托寄物名称（契约 1.5，cn-#162）；为空时包用自己的缺省名称，没有这一栏的包忽略
 */
public record ShipmentOptions(
        boolean signature,
        Money insuranceAmount,
        String hazmatClass,
        boolean poBox,
        String labelRemark,
        boolean courierPickup,
        String goodsName) {

    /** 契约 1.3、1.4 的写法：不带托寄物名称。 */
    public ShipmentOptions(
            boolean signature,
            Money insuranceAmount,
            String hazmatClass,
            boolean poBox,
            String labelRemark,
            boolean courierPickup) {
        this(signature, insuranceAmount, hazmatClass, poBox, labelRemark, courierPickup, null);
    }

    /** 契约 1.2 及以前的写法：不通知上门取件。 */
    public ShipmentOptions(
            boolean signature, Money insuranceAmount, String hazmatClass, boolean poBox, String labelRemark) {
        this(signature, insuranceAmount, hazmatClass, poBox, labelRemark, false, null);
    }
}
