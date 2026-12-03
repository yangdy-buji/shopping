/**
 * 电子发票能力契约（中国站 C3-4b，cn-#38；中国站设计 §5.8）。入口 {@link com.yuanyuan.spi.invoice.InvoiceProvider}：必备的开票端口（开蓝票、查询），
 * 可选的红冲端口与回调端口。
 *
 * <p>开票是异步的：开蓝票只表示服务商已受理（返回服务商流水号），结果靠查询或回调得到。平台的开票请求号（{@code requestNo}）同时是幂等键：
 * 同一请求号重复提交必须得到同一张发票，不重复开具。金额一律 {@code Money}（人民币，两位小数），行金额为含税金额（价内含税，C3-4a 拆出的税额照传，
 * 包不重算）。渠道故障与请求非法用 {@link com.yuanyuan.spi.SpiException} 的分类与 {@link InvoiceReasons} 原因码表达；服务商明确拒开是
 * {@link InvoiceSubmission.Rejected}（结果，不是异常）。买家抬头里的姓名、税号、手机、邮箱属于个人信息，{@code toString}、异常消息与日志不得出现。
 */
package com.yuanyuan.spi.invoice;
