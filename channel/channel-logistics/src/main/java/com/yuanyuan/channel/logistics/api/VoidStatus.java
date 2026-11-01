package com.yuanyuan.channel.logistics.api;

/** 面单作废（退费）结果：结果可能异步，经 ChannelVoidResultEvent 回传。 */
public enum VoidStatus {
    NONE,
    SUBMITTED,
    REFUNDED,
    REJECTED
}
