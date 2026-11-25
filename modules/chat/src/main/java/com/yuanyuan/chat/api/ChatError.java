package com.yuanyuan.chat.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 在线聊天错误码（前缀 CHAT_）。中英文提示在 common-core 的 i18n 资源里。 */
public enum ChatError implements ErrorCode {
    /** 会话不存在，或不属于当前访客（越权同样 404）。 */
    CHAT_NOT_FOUND(ErrorCategory.NOT_FOUND, "The conversation was not found."),
    /** 会话已被别处改变（接管、关闭），乐观锁冲突。 */
    CHAT_CONFLICT(ErrorCategory.CONFLICT, "This conversation was changed elsewhere. Reload and try again."),
    /** 坐席没有切到在线，不能接起或接管。 */
    CHAT_AGENT_OFFLINE(ErrorCategory.CONFLICT, "Set yourself online before taking a conversation."),
    /** 坐席接待数已到上限。 */
    CHAT_AGENT_FULL(ErrorCategory.CONFLICT, "You have reached the maximum number of conversations."),
    /** 转交的目标坐席不在线。 */
    CHAT_TARGET_OFFLINE(ErrorCategory.CONFLICT, "That colleague is not online."),
    /** 转交的目标坐席接待数已到上限。 */
    CHAT_TARGET_FULL(ErrorCategory.CONFLICT, "That colleague has reached the maximum number of conversations."),
    /** 开关 chat.enabled 关闭。 */
    CHAT_DISABLED(ErrorCategory.UNAVAILABLE, "Chat is not available right now.");

    private final ErrorCategory category;
    private final String message;

    ChatError(ErrorCategory category, String message) {
        this.category = category;
        this.message = message;
    }

    @Override
    public String code() {
        return name();
    }

    @Override
    public ErrorCategory category() {
        return category;
    }

    @Override
    public String defaultMessage() {
        return message;
    }
}
