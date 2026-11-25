package com.yuanyuan.chat.api;

import java.util.Set;

/**
 * 坐席处理会话（调用方 web-admin，权限 chat:agent；设计 22-B2B 贸易站 §6.2）。会话不存在或已匿名化抛 CHAT_NOT_FOUND，
 * 状态已被别处改变抛 CHAT_CONFLICT。操作者由接口层从员工会话取，不来自请求体。
 */
public interface ChatAgentApi {

    /** 这名员工现在能做的事（与执行同一套判定）；不含在线与接待上限，那两项以执行时为准。 */
    Set<ChatAgentAction> actions(ChatAgentSessionView session, long agentId);

    /** 接起排队中的会话：须在线且未满；已由自己接起时直接返回。 */
    ChatAgentSessionView accept(long sessionId, long agentId);

    /** 接管会话（AI 接待、留言、没接起的；已关闭但还能继续的会重开）：须在线或暂离，不限接待数。别人正在人工接待的要先转交。 */
    ChatAgentSessionView takeOver(long sessionId, long agentId);

    /** 坐席发消息：只能是自己正在接待的会话；clientMessageId 幂等。需要译文时先译后发（最多等 8 秒），译不成照发并标注；不要在事务里调。 */
    default ChatMessageView send(long sessionId, long agentId, String clientMessageId, String text) {
        return send(sessionId, agentId, clientMessageId, text, null);
    }

    /** @param translation 坐席预览并确认过的译文（{@link ChatTranslationApi#preview}）；null 由系统翻译 */
    ChatMessageView send(long sessionId, long agentId, String clientMessageId, String text, String translation);

    /** 结束自己接待的会话。 */
    void end(long sessionId, long agentId);

    /** 转交给另一名在线且未满的坐席。 */
    ChatAgentSessionView transfer(long sessionId, long fromAgentId, long toAgentId);

    /** 清除待跟进。 */
    void clearFollowup(long sessionId, long agentId);

    /** 下行连接；归属由调用方先核对（{@link ChatSessionQueryApi}）。同一员工同一会话最多 5 条。 */
    ChatStreamSubscription stream(
            long sessionId, long agentId, int after, ChatStreamListener<ChatAgentSessionView> listener);
}
