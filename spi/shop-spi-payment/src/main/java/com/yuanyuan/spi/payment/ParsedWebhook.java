package com.yuanyuan.spi.payment;

/**
 * @param event 标准化事件；不关心的事件类型为空（平台只落收件箱、不发布）
 */
public record ParsedWebhook(String channelEventId, String rawType, PaymentEvent event) {}
