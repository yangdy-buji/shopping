package com.yuanyuan.channel.messaging.api;

/**
 * 供应商受理结果。
 *
 * @param channel 渠道
 * @param provider 实际发送的供应商标识（如 smtp），写入发送日志 provider 字段
 * @param providerMessageId 供应商返回的消息 id，回执、退信与投诉关联用
 */
public record SendReceipt(MessageChannel channel, String provider, String providerMessageId) {}
