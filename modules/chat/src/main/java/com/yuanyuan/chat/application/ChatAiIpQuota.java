package com.yuanyuan.chat.application;

/** 同一来源 IP 每个 UTC 日的 AI 轮数。只存 IP 的 HMAC，两天过期，不落库；存储不可用一律放行。 */
public interface ChatAiIpQuota {

    /** 记下会话最近一条买家消息的来源：AI 那一轮可能在别的实例上起。 */
    void seen(long sessionId, String clientIp);

    /** 会话的来源当日轮数加一；到上限返回 false。不知道来源不限。 */
    boolean count(long sessionId, int max);
}
