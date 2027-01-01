/**
 * 同城即时配送能力契约（中国站，cn-#170；设计 24 页 §6）。入口 {@link com.yuanyuan.spi.instant.InstantProvider}：必备的配送端口（询价、下单、取消、查单），
 * 可选的回调端口。与物流契约分开：没有运单和面单，按距离计费，骑手按分钟接单与送达，取消可能有违约金。
 *
 * <p>坐标一律 GCJ-02（腾讯、高德坐标系）。金额一律 {@code Money}（人民币，两位小数）。平台配送单号（{@code clientOrderNo}）一次性使用：同一配送单号只叫一次骑手，
 * 重新叫骑手用新单号。结果未知时抛 {@code UNKNOWN_OUTCOME}，平台不得换单号重叫，先等回调或人工核对，免得叫来两个骑手。
 *
 * <p>渠道故障与请求非法用 {@link com.yuanyuan.spi.SpiException} 的分类与 {@link InstantReasons} 原因码表达；服务商明确不接单是
 * {@link InstantOrderOutcome.Rejected}（结果，不是异常）。收发件人与骑手的姓名、电话、地址、坐标是个人信息，{@code toString}、异常消息与日志不得出现。
 */
package com.yuanyuan.spi.instant;
