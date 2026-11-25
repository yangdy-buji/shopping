package com.yuanyuan.chat.api;

import java.time.Instant;

/** AI 接待的后台只读信息（调用方 web-admin）。 */
public interface ChatAiAdminApi {

    /** AI 能不能接待这个会话、最近一次为什么从 AI 转出。会话不存在或已匿名化抛 CHAT_NOT_FOUND。 */
    SessionAi sessionAi(long sessionId);

    /** AI 接待的系统提示有多大（估算）。 */
    PromptSize promptSize();

    /** AI 现在不能接待这个会话的原因。 */
    enum AiOff {
        /** chat.ai、agent.ai 关着，或 agent.suggest-only 开着。 */
        DISABLED,
        BUDGET,
        /** 连续失败，暂停中（只看本实例）。 */
        DEGRADED,
        /** 本会话的 AI 轮数到上限。 */
        SESSION_LIMIT,
        /** 访客或来源 IP 当日的 AI 轮数到上限。 */
        VISITOR_LIMIT
    }

    /**
     * @param off 不能接待的原因；能接待为 null
     * @param handoffReason 最近一次从 AI 转出的原因（会话事件的 reason）；没转出过为 null
     * @param handoffCause AI 那一轮的去向（会话事件 AI 的 reason，如 TIMEOUT、BLOCKED）；没有为 null
     * @param handoffAt 最近一次转出的时间
     */
    record SessionAi(AiOff off, String handoffReason, String handoffCause, Instant handoffAt) {}

    /**
     * 估算的 token 数：英文等 ASCII 字符每 4 个算 1 个（与 AI 网关的预算预检同口径），其余字符每个算 1 个。
     *
     * @param instructions 固定的说明部分
     * @param limit 超过它就该改成先检索再回答（设计 22-B2B 贸易站 §7.4）
     */
    record PromptSize(int instructions, int catalog, int articles, int limit, int itemCount, int articleCount) {

        public int total() {
            return instructions + catalog + articles;
        }

        public boolean over() {
            return total() > limit;
        }
    }
}
