package com.yuanyuan.chat.domain;

import com.yuanyuan.chat.api.ChatAgentAction;
import com.yuanyuan.chat.api.ChatHandoffReason;
import com.yuanyuan.chat.api.ChatSessionStatus;
import com.yuanyuan.chat.api.ChatSystemCode;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * 会话路由（设计 22-B2B 贸易站 §6.1、§6.2）。纯函数：输入当前状态、发生的事与此刻的可用情况，输出去向与要做的事；不读库、不看时间。
 * 展示与执行共用这一份判定。
 */
public final class ChatRoutingPolicy {

    /** 连续多少次表示没解决就转人工。 */
    public static final int UNRESOLVED_LIMIT = 2;

    private ChatRoutingPolicy() {}

    public enum Event {
        /** 买家发来一条消息（已关闭而可继续的会话即重开）。 */
        BUYER_MESSAGE,
        /** 转人工。 */
        HANDOFF,
        /** 等待坐席超时，或等待期间坐席全部离线。 */
        WAIT_TIMEOUT,
        /** 坐席接起排队中的会话。 */
        AGENT_ACCEPT,
        /** 坐席接管。 */
        AGENT_TAKEOVER,
        /** 人工会话里坐席离线且买家消息超时未回。 */
        AGENT_ABSENT,
        AGENT_END,
        BUYER_CLOSE,
        IDLE_TIMEOUT,
        /** AI 答不了（故障、超预算、轮数上限、开关关闭）。 */
        AI_FAILED
    }

    /**
     * @param handoff 转人工的原因；event 不是 HANDOFF 时为 null
     * @param aiAvailable AI 现在能接待
     * @param agentAvailable 有在线且未满的坐席
     * @param autoHeld 在“转人工超时后不再自动转”的期限内
     * @param reopenable 已关闭会话还能继续
     * @param unanswered 有买家消息还没有任何回复
     * @param messageSaved 已告知过“留言已保存”且还没处理
     * @param handoffRepeated 上次转人工之后没有新的买家消息
     * @param contactSubmitted 已提交联系方式
     * @param cardRound 上次弹卡片时的买家消息数；没弹过为 null
     * @param buyerRounds 现在的买家消息数
     * @param cardGap 卡片没提交时，隔多少条买家消息才再弹
     */
    public record Input(
            ChatSessionStatus status,
            Event event,
            ChatHandoffReason handoff,
            boolean aiAvailable,
            boolean agentAvailable,
            boolean autoHeld,
            boolean reopenable,
            boolean unanswered,
            boolean messageSaved,
            boolean handoffRepeated,
            boolean contactSubmitted,
            Integer cardRound,
            int buyerRounds,
            int cardGap) {}

    /**
     * @param allowed false 表示当前状态不允许，其余字段无意义
     * @param system 依次写入的系统消息
     * @param showCard 弹一次联系方式卡片
     * @param holdAuto 开始“不再自动转人工”的期限
     * @param handoffRequested 需要人工（发事件）；进没进队列看 to
     * @param leaveMessage 置待跟进：买家的话没有人能回
     */
    public record Decision(
            boolean allowed,
            ChatSessionStatus to,
            List<ChatSystemCode> system,
            boolean showCard,
            boolean holdAuto,
            boolean handoffRequested,
            boolean leaveMessage) {

        public Decision {
            system = List.copyOf(system);
        }
    }

    public static Decision decide(Input in) {
        return switch (in.event()) {
            case BUYER_MESSAGE -> buyerMessage(in);
            case HANDOFF -> {
                Decision d = handoff(in);
                // 没有新消息又点一次、去向也没变：不重复提示、不重复发事件
                yield d.allowed() && in.handoffRepeated() && d.to() == in.status() ? stay(in) : d;
            }
            case WAIT_TIMEOUT -> waitTimeout(in);
            case AGENT_ACCEPT ->
                in.status() == ChatSessionStatus.WAITING_HUMAN
                        ? go(ChatSessionStatus.HUMAN_ACTIVE, ChatSystemCode.AGENT_JOINED)
                        : refuse(in);
            case AGENT_TAKEOVER -> takeOver(in);
            case AGENT_ABSENT -> agentAbsent(in);
            case AGENT_END -> in.status() == ChatSessionStatus.HUMAN_ACTIVE ? close(in) : refuse(in);
            case BUYER_CLOSE, IDLE_TIMEOUT -> in.status() == ChatSessionStatus.CLOSED ? refuse(in) : close(in);
            case AI_FAILED -> aiFailed(in);
        };
    }

    // ---------------------------------------------------------------- 买家消息

    private static Decision buyerMessage(Input in) {
        return switch (in.status()) {
            case NEW -> route(in, List.of(), true);
            case CLOSED -> in.reopenable() ? route(in, List.of(ChatSystemCode.REOPENED), true) : refuse(in);
            case WAITING_HUMAN, HUMAN_ACTIVE -> stay(in);
            // AI 能答就由它答；不能答时按“不可用”处理
            case AI_ACTIVE -> in.aiAvailable() ? stay(in) : aiFailed(in);
            case MESSAGE_ONLY ->
                in.agentAvailable() || in.aiAvailable()
                        ? route(in, List.of(), true)
                        : new Decision(
                                true,
                                ChatSessionStatus.MESSAGE_ONLY,
                                in.messageSaved() ? List.of() : List.of(ChatSystemCode.MESSAGE_SAVED),
                                cardDue(in),
                                false,
                                false,
                                true);
        };
    }

    /** 新会话与重新路由：有坐席进队列，否则 AI，都没有只收留言。 */
    private static Decision route(Input in, List<ChatSystemCode> first, boolean hasMessage) {
        List<ChatSystemCode> system = new ArrayList<>(first);
        if (in.agentAvailable()) {
            system.add(ChatSystemCode.WAITING);
            return new Decision(true, ChatSessionStatus.WAITING_HUMAN, system, false, false, true, false);
        }
        if (in.aiAvailable()) {
            return new Decision(true, ChatSessionStatus.AI_ACTIVE, system, false, false, false, false);
        }
        return messageOnly(in, system, hasMessage, false);
    }

    private static Decision messageOnly(
            Input in, List<ChatSystemCode> first, boolean hasMessage, boolean handoffRequested) {
        List<ChatSystemCode> system = new ArrayList<>(first);
        system.add(ChatSystemCode.NO_AGENT);
        if (hasMessage) {
            system.add(ChatSystemCode.MESSAGE_SAVED);
        }
        return new Decision(
                true, ChatSessionStatus.MESSAGE_ONLY, system, cardDue(in), false, handoffRequested, hasMessage);
    }

    // ---------------------------------------------------------------- 转人工

    private static Decision handoff(Input in) {
        boolean queue = in.agentAvailable()
                && (in.handoff().byBuyer() || !(in.status() == ChatSessionStatus.AI_ACTIVE && in.autoHeld()));
        return switch (in.status()) {
            case WAITING_HUMAN, HUMAN_ACTIVE -> stay(in);
            case CLOSED -> refuse(in);
            case AI_ACTIVE, NEW, MESSAGE_ONLY -> {
                if (queue) {
                    yield new Decision(
                            true,
                            ChatSessionStatus.WAITING_HUMAN,
                            List.of(ChatSystemCode.WAITING),
                            false,
                            false,
                            true,
                            false);
                }
                if (in.aiAvailable()) {
                    // 没有坐席时不假装排队也不停答：弹一次卡片，AI 继续回答其他问题；自动触发由 AI 自己的话说明，不另写系统消息
                    yield new Decision(
                            true,
                            ChatSessionStatus.AI_ACTIVE,
                            in.handoff().byBuyer() ? List.of(ChatSystemCode.NO_AGENT) : List.of(),
                            cardDue(in),
                            false,
                            true,
                            false);
                }
                if (in.status() == ChatSessionStatus.MESSAGE_ONLY) {
                    yield new Decision(
                            true,
                            ChatSessionStatus.MESSAGE_ONLY,
                            List.of(ChatSystemCode.NO_AGENT),
                            cardDue(in),
                            false,
                            true,
                            in.unanswered());
                }
                yield messageOnly(in, List.of(), in.unanswered(), true);
            }
        };
    }

    private static Decision waitTimeout(Input in) {
        if (in.status() != ChatSessionStatus.WAITING_HUMAN) {
            return refuse(in);
        }
        if (in.aiAvailable()) {
            return new Decision(
                    true,
                    ChatSessionStatus.AI_ACTIVE,
                    List.of(ChatSystemCode.AI_TAKEOVER),
                    cardDue(in),
                    true,
                    false,
                    false);
        }
        Decision d = messageOnly(in, List.of(), in.unanswered(), false);
        return new Decision(true, d.to(), d.system(), d.showCard(), true, false, d.leaveMessage());
    }

    // ---------------------------------------------------------------- 坐席

    private static Decision takeOver(Input in) {
        return switch (in.status()) {
            case HUMAN_ACTIVE -> refuse(in);
            case CLOSED ->
                in.reopenable()
                        ? new Decision(
                                true,
                                ChatSessionStatus.HUMAN_ACTIVE,
                                List.of(ChatSystemCode.REOPENED, ChatSystemCode.AGENT_JOINED),
                                false,
                                false,
                                false,
                                false)
                        : refuse(in);
            case NEW, WAITING_HUMAN, AI_ACTIVE, MESSAGE_ONLY ->
                go(ChatSessionStatus.HUMAN_ACTIVE, ChatSystemCode.AGENT_JOINED);
        };
    }

    private static Decision agentAbsent(Input in) {
        if (in.status() != ChatSessionStatus.HUMAN_ACTIVE) {
            return refuse(in);
        }
        if (in.aiAvailable()) {
            return new Decision(
                    true,
                    ChatSessionStatus.AI_ACTIVE,
                    List.of(ChatSystemCode.AGENT_LEFT, ChatSystemCode.AI_TAKEOVER),
                    cardDue(in),
                    false,
                    false,
                    false);
        }
        if (in.agentAvailable()) {
            return new Decision(
                    true,
                    ChatSessionStatus.WAITING_HUMAN,
                    List.of(ChatSystemCode.AGENT_LEFT, ChatSystemCode.WAITING),
                    false,
                    false,
                    true,
                    false);
        }
        return messageOnly(in, List.of(ChatSystemCode.AGENT_LEFT), in.unanswered(), true);
    }

    /**
     * 一名坐席对会话能做的事（展示用；执行时经 {@link #decide} 与 ChatAgentService 再判一次）。
     *
     * @param mine 正由这名坐席人工接待
     */
    public static Set<ChatAgentAction> agentActions(
            ChatSessionStatus status, boolean mine, boolean reopenable, boolean needsFollowup) {
        Set<ChatAgentAction> out = EnumSet.noneOf(ChatAgentAction.class);
        if (allows(status, Event.AGENT_ACCEPT, reopenable)) {
            out.add(ChatAgentAction.ACCEPT);
        }
        if (allows(status, Event.AGENT_TAKEOVER, reopenable)) {
            out.add(ChatAgentAction.TAKE_OVER);
        }
        if (mine) {
            out.add(ChatAgentAction.SEND);
            out.add(ChatAgentAction.TRANSFER);
            if (allows(status, Event.AGENT_END, reopenable)) {
                out.add(ChatAgentAction.END);
            }
        }
        if (needsFollowup) {
            out.add(ChatAgentAction.CLEAR_FOLLOWUP);
        }
        return out;
    }

    /** 坐席的动作只看状态与能不能重开，其余条件不影响是否允许。 */
    private static boolean allows(ChatSessionStatus status, Event event, boolean reopenable) {
        return decide(new Input(
                        status, event, null, false, false, false, reopenable, false, false, false, false, null, 0, 1))
                .allowed();
    }

    // ---------------------------------------------------------------- AI 与关闭

    private static Decision aiFailed(Input in) {
        if (in.status() != ChatSessionStatus.AI_ACTIVE) {
            return refuse(in);
        }
        if (in.agentAvailable()) {
            return new Decision(
                    true,
                    ChatSessionStatus.WAITING_HUMAN,
                    List.of(ChatSystemCode.AI_UNAVAILABLE, ChatSystemCode.WAITING),
                    false,
                    false,
                    true,
                    false);
        }
        return messageOnly(
                in, List.of(ChatSystemCode.AI_UNAVAILABLE), in.unanswered() || in.event() == Event.BUYER_MESSAGE, true);
    }

    private static Decision close(Input in) {
        return new Decision(
                true,
                ChatSessionStatus.CLOSED,
                List.of(ChatSystemCode.CLOSED),
                false,
                false,
                false,
                in.unanswered() && in.event() != Event.AGENT_END);
    }

    // ---------------------------------------------------------------- 卡片与“没解决”

    /** 没提交过，且没弹过或已隔够轮数。 */
    private static boolean cardDue(Input in) {
        return !in.contactSubmitted() && (in.cardRound() == null || in.buyerRounds() - in.cardRound() >= in.cardGap());
    }

    /** “没解决”计数：买家表示没解决加一；AI 给出有引用的回答或买家换话题清零；其他不变。 */
    public static int unresolvedCount(
            int current, boolean buyerUnresolved, boolean answeredWithCitation, boolean topicChanged) {
        int base = answeredWithCitation || topicChanged ? 0 : current;
        return buyerUnresolved ? base + 1 : base;
    }

    public static boolean unresolvedHandoff(int count) {
        return count >= UNRESOLVED_LIMIT;
    }

    // ----------------------------------------------------------------

    private static Decision go(ChatSessionStatus to, ChatSystemCode code) {
        return new Decision(true, to, List.of(code), false, false, false, false);
    }

    private static Decision stay(Input in) {
        return new Decision(true, in.status(), List.of(), false, false, false, false);
    }

    private static Decision refuse(Input in) {
        return new Decision(false, in.status(), List.of(), false, false, false, false);
    }
}
