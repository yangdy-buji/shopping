package com.yuanyuan.chat.api;

/**
 * 买家侧调用方。会话归属只按它判定：已登录只认会话绑定的联系人；匿名只认访客凭证自己的、没绑定联系人的会话。
 * 已绑定联系人的凭证只有同一联系人登录时才认，匿名请求带着它等于没有凭证。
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
