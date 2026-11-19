/**
 * 供应链核心（平台 SPI 计划 S3）：供应商与连接、货源商品与绑定（键 offer_id）、采购单状态机与提交循环、路由与换源、Webhook 收件箱、对账、
 * 异常工单。设计分页：17-供应链（货源与供应商对接）「架构与模块划分」「领域模型与数据表」「核心流程」；20-子系统联通性评审 B1、B2、B9。
 * 只经货源契约（shop-spi-supply）与运行时 SpiInvoker 调用接入包；虚拟仓可售数经 inventory :: api 同步写入；不依赖履约
 * （履约 → supply :: api 单向，供应链只发事件，待定 S3-1）。不依赖售后 api（平台 SPI S6）：履约 → 供应链、售后 → 履约已有，
 * 供应链再依赖售后会成环；索赔监听只订阅售后事件（原因码在事件上）。
 */
@org.springframework.modulith.ApplicationModule(
        id = "supply",
        displayName = "供应链",
        allowedDependencies = {"config :: api", "inventory :: api"})
package com.yuanyuan.supply;
