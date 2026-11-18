package com.yuanyuan.spi.logistics;

import com.yuanyuan.common.Money;

/**
 * 已买到的面单。
 *
 * @param carrierCode 标准承运商码
 * @param serviceLevel 标准服务码
 * @param labelFormat PDF / ZPL
 * @param qrCodeUrl 退货面单的免打印二维码（承运商支持时）
 */
public record PurchasedLabel(
        String providerShipmentId,
        String carrierCode,
        String serviceLevel,
        String trackingNo,
        String labelUrl,
        String labelFormat,
        String qrCodeUrl,
        Money postage) {}
