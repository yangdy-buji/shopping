/**
 * 货源能力契约（平台 SPI 计划 S2；供应链页「供应商 SPI 设计」、SPI 规范页「能力提供方的统一外形」）。入口 {@link
 * com.yuanyuan.spi.supply.SupplierProvider}：必备的下单端口 {@link com.yuanyuan.spi.supply.OrderPort} 与健康检查，七个可选端口（目录、库存、
 * 运费、付款、追踪、索赔、webhook），用 {@link com.yuanyuan.spi.supply.SupplyProfile} 声明能力、履约模式、付款方式与可推送的事件主题。
 *
 * <p>下单是可续传的多步协议：{@link com.yuanyuan.spi.supply.OrderPort#submit} 每次返回 {@link com.yuanyuan.spi.supply.SubmitOutcome}，其中的
 * {@link com.yuanyuan.spi.supply.AdapterState} 由平台原样落库、下次带回，包本身无状态。业务结果（被拒、需人工处理）在返回值里表达；外部故障用
 * {@link com.yuanyuan.spi.SpiException} 的分类表达，结果未知（{@code UNKNOWN_OUTCOME}）时平台先 {@code findByExternalRef} 再决定是否重提。
 *
 * <p>标准模型只用 JDK 类型与 {@code Money}；供应商专属字段放 {@code attributes}，原始报文由平台存档。
 */
package com.yuanyuan.spi.supply;
