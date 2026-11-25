package com.yuanyuan.chat.domain;

/** 现在能不能由 AI 接待（开关、预算、服务商状态）。步 3 没有 AI，恒为 false；步 4 换实现。 */
public interface ChatAiAvailability {

    boolean available();
}
