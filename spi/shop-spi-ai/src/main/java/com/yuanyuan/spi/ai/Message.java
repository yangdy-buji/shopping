package com.yuanyuan.spi.ai;

import java.util.Objects;

/**
 * 一条对话消息（纯文本）。正文可能含业务数据，{@code toString} 不输出。
 *
 * @param role 角色
 * @param text 正文
 */
public record Message(Role role, String text) {

    public enum Role {
        USER,
        ASSISTANT
    }

    public Message {
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(text, "text");
    }

    public static Message user(String text) {
        return new Message(Role.USER, text);
    }

    public static Message assistant(String text) {
        return new Message(Role.ASSISTANT, text);
    }

    @Override
    public String toString() {
        return "Message[role=" + role + ", length=" + text.length() + "]";
    }
}
