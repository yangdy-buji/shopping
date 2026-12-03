/**
 * 电子发票（中国站 C3-4c，变更 cn-#39）。设计分页：23-中国站（vsshop.cn）§5.8。
 * 买家对子单申请开票；子单完成后开蓝票，退款或改抬头后先红冲再按剩余金额重开。发票服务商只经 {@code channel-tax :: api} 调用，
 * 不在数据库事务里、不在事件监听器里（监听器只记状态，定时任务提交与查询）；开票取数只经 {@code trade :: api}。
 */
@org.springframework.modulith.ApplicationModule(
        id = "invoice",
        displayName = "电子发票",
        allowedDependencies = {"trade :: api", "channel-tax :: api"})
package com.yuanyuan.invoice;
