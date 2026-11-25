package com.yuanyuan.chat.api;

import java.util.List;
import java.util.Optional;

/**
 * 买家侧聊天（调用方 web-b2b，设计 22-B2B 贸易站 §6、§8）。别人的、不存在的、已匿名化的会话一律 {@code CHAT_NOT_FOUND}（404）。
 * 开关 {@code chat.enabled}、限频与人机验证在接口层；人机验证在 {@link #open} 之前做，已有未关闭会话（{@link #openSession}）不需要。
 */
public interface ChatBuyerApi {

    /**
     * 每个请求先调：已登录而访客凭证还没绑定联系人时，绑定它与它名下没有归属的会话，并换发凭证（旧的立即作废）。
     * 返回之后各方法要用的调用方；newVisitorToken 非空时接口层写进 Cookie。
     */
    Identity identify(ChatCaller caller);

    /** 忘记这个浏览器：作废访客凭证（不论是否绑定联系人），会话留给后台处理。不动登录，不绑定。幂等。 */
    void forget(String visitorToken);

    /** 调用方未关闭的会话。 */
    Optional<ChatSessionView> openSession(ChatCaller caller);

    /** 未关闭的会话；没有则取最近一次关闭、还能继续的会话。 */
    Optional<ChatSessionView> current(ChatCaller caller);

    /** 建会话（状态 NEW，首条消息或转人工时才路由）；已有未关闭的会话直接返回它。 */
    Opened open(ChatCaller caller, OpenCommand cmd);

    ChatSessionView session(ChatCaller caller, long sessionId);

    /** 发消息；同一 clientMessageId 返回首次那条。已关闭而仍可继续的会话自动重开；超过期限 {@code CHAT_CONFLICT}。 */
    ChatMessageView send(ChatCaller caller, long sessionId, SendCommand cmd);

    /** 序号大于 after 的消息（升序，最多 100 条）与会话；记为买家在线。 */
    MessagePage messages(ChatCaller caller, long sessionId, int after, int limit);

    /**
     * 下行连接：先推会话，再推序号大于 after 的消息，之后按序补齐。同一访客在同一会话超过 5 条、同一 IP 超过 20 条或总额用尽抛
     * COMMON_RATE_LIMITED。每 30 秒复核归属。
     *
     * @param clientIp 只用于计并发，不落库
     */
    ChatStreamSubscription stream(
            ChatCaller caller,
            long sessionId,
            int after,
            String clientIp,
            ChatStreamListener<ChatSessionView> listener);

    /** 会话带入的商品链接名（当前商品在前，其次选品清单，最多 30 个）：联系方式卡片生成询盘时用。 */
    List<String> interest(ChatCaller caller, long sessionId);

    ChatSessionView handoff(ChatCaller caller, long sessionId);

    /** 买家关闭；已关闭时不做任何事。 */
    void close(ChatCaller caller, long sessionId);

    /** 联系方式已提交并生成（或并入）商机：记商机号、置待跟进、不再弹卡片；已有别的商机（原来那条已关闭）换成新的。幂等。调用方先核对归属。 */
    void attachOpportunity(long sessionId, String opportunityNo);

    /** 同 {@link #attachOpportunity}，但只在会话还没有商机时写（重放、事件补挂）：不换掉后来的，也不让处理过的待跟进再冒出来。 */
    void attachOpportunityIfAbsent(long sessionId, String opportunityNo);

    /** 调用方最近一次说过话的会话（未关闭或仍可继续）；没有为空。 */
    Optional<Long> recentConversation(ChatCaller caller);

    /**
     * @param language en / zh
     * @param page 页面路径（只留路径）
     * @param listingSlug 当前商品；没有为 null
     * @param listSlugs 选品清单，最多 30 个
     */
    record OpenCommand(String language, String page, String listingSlug, List<String> listSlugs) {}

    /** @param newVisitorToken 换发的访客令牌；没有换发为 null */
    record Identity(ChatCaller caller, String newVisitorToken) {

        @Override
        public String toString() {
            return "Identity[caller=" + caller + "]";
        }
    }

    /** @param newVisitorToken 新发的访客令牌，接口层写进 Cookie；沿用原访客为 null */
    record Opened(ChatSessionView session, boolean created, String newVisitorToken) {

        @Override
        public String toString() {
            return "Opened[session=" + session.id() + ", created=" + created + "]";
        }
    }

    /**
     * @param clientMessageId {@code [A-Za-z0-9_-]{8,64}}
     * @param text 1–4000 字
     * @param page 发消息时所在页面；null 不更新
     * @param listingSlug 发消息时的商品；page 为 null 时忽略
     * @param clientIp 来源 IP，只用于按来源限 AI 轮数（只存 HMAC，不落库）；null 不计
     */
    record SendCommand(String clientMessageId, String text, String page, String listingSlug, String clientIp) {

        /** 没有来源 IP 的。 */
        public SendCommand(String clientMessageId, String text, String page, String listingSlug) {
            this(clientMessageId, text, page, listingSlug, null);
        }

        @Override
        public String toString() {
            return "SendCommand[clientMessageId=" + clientMessageId + "]";
        }
    }

    record MessagePage(List<ChatMessageView> items, ChatSessionView session) {}
}
