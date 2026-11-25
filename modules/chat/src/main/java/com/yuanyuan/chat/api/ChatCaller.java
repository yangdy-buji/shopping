package com.yuanyuan.chat.api;

/**
 * 买家侧调用方。会话归属只按它判定，不看路径里的会话号以外的任何输入。
 *
 * @param visitorToken 访客 Cookie 的原值；没有为 null
 * @param contactId 已登录的采购商联系人 id；未登录为 null
 */
public record ChatCaller(String visitorToken, Long contactId) {

    /** 访客令牌是凭证，不输出。 */
    @Override
    public String toString() {
        return "ChatCaller[contactId=" + contactId + "]";
    }
}
