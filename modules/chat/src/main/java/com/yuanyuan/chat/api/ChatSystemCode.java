package com.yuanyuan.chat.api;

/** 系统消息代码；文案是资源 {@code CHAT_SYSTEM.<代码>}，按会话语言渲染，不承诺时效。 */
public enum ChatSystemCode {
    WAITING,
    AGENT_JOINED,
    AGENT_LEFT,
    AI_TAKEOVER,
    NO_AGENT,
    MESSAGE_SAVED,
    CLOSED,
    REOPENED,
    AI_UNAVAILABLE
}
