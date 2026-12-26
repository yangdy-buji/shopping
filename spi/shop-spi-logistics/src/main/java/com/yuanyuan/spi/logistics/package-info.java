/**
 * 物流能力契约（平台 SPI 计划 M3；SPI 规范页「能力提供方的统一外形」、履约页「物流供应商扩展：Logistics SPI」）。入口 {@link
 * com.yuanyuan.spi.logistics.ShippingProvider}：比价、面单、轨迹、交接、地址校验、预计送达、实际运费七个可选端口与必备的 webhook 端口。
 *
 * <p>契约里只出现平台的标准承运商码（USPS、UPS、FEDEX……）与标准服务码（USPS_GROUND_ADVANTAGE……）；供应商自己的承运商码由平台按
 * {@code carrier_mapping} 表转成 JSON 放进 {@code CallContext.settings()["carrier-mapping"]}（{@link ShippingSettings#CARRIER_MAPPING}），
 * 包内双向映射。金额一律 {@code Money}（美元，两位小数）。渠道故障与请求非法用 {@link com.yuanyuan.spi.SpiException} 的分类与
 * {@link ShippingReasons} 原因码表达；面单被拒（余额、地址、承运商）是业务结果 {@link ShipmentOutcome.Rejected}，不抛异常。
 */
package com.yuanyuan.spi.logistics;
