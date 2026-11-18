package com.yuanyuan.spi.logistics;

import com.yuanyuan.common.Money;

/**
 * @param signature 需要签收
 * @param insuranceAmount 保价金额，不保价为空
 * @param hazmatClass 平台危险品等级（如 {@code LITHIUM_ION_CONTAINED}），无为空
 * @param poBox 收件地址是 PO Box
 * @param labelRemark 面单备注（包按承运商限长截断）
 */
public record ShipmentOptions(
        boolean signature, Money insuranceAmount, String hazmatClass, boolean poBox, String labelRemark) {}
