package com.yuanyuan.agent.api;

import java.util.Objects;

/**
 * 对话历史里的一条（B2B 对话，b2b-#21）。只有用户与助手两种角色；不含 thinking，不回放。正文可能含业务数据，{@code toString} 不输出。
 *
 * @param role 角色
 * @param text 正文
 */
public record AiTurn(Role role, String text) {

    public enum Role {
        USER,
        ASSISTANT
    }

    public AiTurn {
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(text, "text");
        if (text.isBlank()) {
            throw new IllegalArgumentException("text must not be blank");
        }
    }

    @Override
    public String toString() {
        return "AiTurn[role=" + role + ", length=" + text.length() + "]";
    }
}
