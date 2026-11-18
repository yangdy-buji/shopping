/**
 * 由 {@code com.yuanyuan.supply} 发布的领域事件（只有该模块能构造；平台 SPI 计划 S3，设计变更 platform-spi #320–#349）。
 * 全部带 bizCode（采购单沿用订单的业务身份；库存、成本、下架等与订单无关的事件为供应链的身份 {@code dropship.self.vsmall.2c}），不含收件人信息。
 */
package com.yuanyuan.events.supply;
