package com.yuanyuan.chat.domain;

import static com.yuanyuan.chat.api.ChatSessionStatus.AI_ACTIVE;
import static com.yuanyuan.chat.api.ChatSessionStatus.CLOSED;
import static com.yuanyuan.chat.api.ChatSessionStatus.HUMAN_ACTIVE;
import static com.yuanyuan.chat.api.ChatSessionStatus.MESSAGE_ONLY;
import static com.yuanyuan.chat.api.ChatSessionStatus.NEW;
import static com.yuanyuan.chat.api.ChatSessionStatus.WAITING_HUMAN;
import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.chat.api.ChatAgentAction;
import com.yuanyuan.chat.api.ChatHandoffReason;
import com.yuanyuan.chat.api.ChatSessionStatus;
import com.yuanyuan.chat.domain.ChatRoutingPolicy.Decision;
import com.yuanyuan.chat.domain.ChatRoutingPolicy.Event;
import com.yuanyuan.chat.domain.ChatRoutingPolicy.Input;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/** 路由全表（设计 22-B2B 贸易站 §6.1、§6.2）：每个状态 × 事件 × AI / 坐席可用情况的去向与系统消息。 */
class ChatRoutingPolicyTest {

    static Input input(ChatSessionStatus s, Event e, boolean ai, boolean agent) {
        return new Input(
                s,
                e,
                e == Event.HANDOFF ? ChatHandoffReason.BUYER_REQUEST : null,
                ai,
                agent,
                false,
                true,
                true,
                false,
                false,
                false,
                null,
                1,
                5);
    }

    static Input with(
            Input i, ChatHandoffReason reason, boolean held, boolean submitted, Integer cardRound, int rounds) {
        return new Input(
                i.status(),
                i.event(),
                reason,
                i.aiAvailable(),
                i.agentAvailable(),
                held,
                i.reopenable(),
                i.unanswered(),
                i.messageSaved(),
                i.handoffRepeated(),
                submitted,
                cardRound,
                rounds,
                i.cardGap());
    }

    static Input flags(Input i, boolean reopenable, boolean unanswered) {
        return new Input(
                i.status(),
                i.event(),
                i.handoff(),
                i.aiAvailable(),
                i.agentAvailable(),
                i.autoHeld(),
                reopenable,
                unanswered,
                i.messageSaved(),
                i.handoffRepeated(),
                i.contactSubmitted(),
                i.cardRound(),
                i.buyerRounds(),
                i.cardGap());
    }

    /** 去向与系统消息；“-”为不允许，系统消息用 + 连接。 */
    @ParameterizedTest(name = "{0} {1} ai={2} agent={3} → {4} {5}")
    @CsvSource(
            nullValues = "~",
            value = {
                // 买家消息
                "NEW,BUYER_MESSAGE,false,false,MESSAGE_ONLY,NO_AGENT+MESSAGE_SAVED",
                "NEW,BUYER_MESSAGE,false,true,WAITING_HUMAN,WAITING",
                "NEW,BUYER_MESSAGE,true,false,AI_ACTIVE,~",
                "NEW,BUYER_MESSAGE,true,true,WAITING_HUMAN,WAITING",
                "WAITING_HUMAN,BUYER_MESSAGE,false,false,WAITING_HUMAN,~",
                "WAITING_HUMAN,BUYER_MESSAGE,true,true,WAITING_HUMAN,~",
                "HUMAN_ACTIVE,BUYER_MESSAGE,false,false,HUMAN_ACTIVE,~",
                "HUMAN_ACTIVE,BUYER_MESSAGE,true,true,HUMAN_ACTIVE,~",
                "AI_ACTIVE,BUYER_MESSAGE,true,false,AI_ACTIVE,~",
                "AI_ACTIVE,BUYER_MESSAGE,true,true,AI_ACTIVE,~",
                "AI_ACTIVE,BUYER_MESSAGE,false,true,WAITING_HUMAN,AI_UNAVAILABLE+WAITING",
                "AI_ACTIVE,BUYER_MESSAGE,false,false,MESSAGE_ONLY,AI_UNAVAILABLE+NO_AGENT+MESSAGE_SAVED",
                "MESSAGE_ONLY,BUYER_MESSAGE,false,false,MESSAGE_ONLY,MESSAGE_SAVED",
                "MESSAGE_ONLY,BUYER_MESSAGE,false,true,WAITING_HUMAN,WAITING",
                "MESSAGE_ONLY,BUYER_MESSAGE,true,false,AI_ACTIVE,~",
                "MESSAGE_ONLY,BUYER_MESSAGE,true,true,WAITING_HUMAN,WAITING",
                "CLOSED,BUYER_MESSAGE,false,false,MESSAGE_ONLY,REOPENED+NO_AGENT+MESSAGE_SAVED",
                "CLOSED,BUYER_MESSAGE,false,true,WAITING_HUMAN,REOPENED+WAITING",
                "CLOSED,BUYER_MESSAGE,true,false,AI_ACTIVE,REOPENED",
                // 转人工（买家要求）
                "NEW,HANDOFF,false,false,MESSAGE_ONLY,NO_AGENT+MESSAGE_SAVED",
                "NEW,HANDOFF,false,true,WAITING_HUMAN,WAITING",
                "NEW,HANDOFF,true,false,AI_ACTIVE,NO_AGENT",
                "NEW,HANDOFF,true,true,WAITING_HUMAN,WAITING",
                "AI_ACTIVE,HANDOFF,true,true,WAITING_HUMAN,WAITING",
                "AI_ACTIVE,HANDOFF,true,false,AI_ACTIVE,NO_AGENT",
                "AI_ACTIVE,HANDOFF,false,false,MESSAGE_ONLY,NO_AGENT+MESSAGE_SAVED",
                "MESSAGE_ONLY,HANDOFF,false,false,MESSAGE_ONLY,NO_AGENT",
                "MESSAGE_ONLY,HANDOFF,false,true,WAITING_HUMAN,WAITING",
                "MESSAGE_ONLY,HANDOFF,true,false,AI_ACTIVE,NO_AGENT",
                "WAITING_HUMAN,HANDOFF,false,false,WAITING_HUMAN,~",
                "HUMAN_ACTIVE,HANDOFF,true,true,HUMAN_ACTIVE,~",
                "CLOSED,HANDOFF,true,true,-,~",
                // 等待超时
                "WAITING_HUMAN,WAIT_TIMEOUT,true,false,AI_ACTIVE,AI_TAKEOVER",
                "WAITING_HUMAN,WAIT_TIMEOUT,true,true,AI_ACTIVE,AI_TAKEOVER",
                "WAITING_HUMAN,WAIT_TIMEOUT,false,false,MESSAGE_ONLY,NO_AGENT+MESSAGE_SAVED",
                "WAITING_HUMAN,WAIT_TIMEOUT,false,true,MESSAGE_ONLY,NO_AGENT+MESSAGE_SAVED",
                "HUMAN_ACTIVE,WAIT_TIMEOUT,true,true,-,~",
                "AI_ACTIVE,WAIT_TIMEOUT,true,true,-,~",
                // 坐席接起、接管
                "WAITING_HUMAN,AGENT_ACCEPT,true,true,HUMAN_ACTIVE,AGENT_JOINED",
                "AI_ACTIVE,AGENT_ACCEPT,true,true,-,~",
                "HUMAN_ACTIVE,AGENT_ACCEPT,true,true,-,~",
                "CLOSED,AGENT_ACCEPT,true,true,-,~",
                "NEW,AGENT_TAKEOVER,true,true,HUMAN_ACTIVE,AGENT_JOINED",
                "WAITING_HUMAN,AGENT_TAKEOVER,true,true,HUMAN_ACTIVE,AGENT_JOINED",
                "AI_ACTIVE,AGENT_TAKEOVER,true,true,HUMAN_ACTIVE,AGENT_JOINED",
                "MESSAGE_ONLY,AGENT_TAKEOVER,false,false,HUMAN_ACTIVE,AGENT_JOINED",
                "CLOSED,AGENT_TAKEOVER,false,false,HUMAN_ACTIVE,REOPENED+AGENT_JOINED",
                "HUMAN_ACTIVE,AGENT_TAKEOVER,true,true,-,~",
                // 坐席离线且未回
                "HUMAN_ACTIVE,AGENT_ABSENT,true,true,AI_ACTIVE,AGENT_LEFT+AI_TAKEOVER",
                "HUMAN_ACTIVE,AGENT_ABSENT,false,true,WAITING_HUMAN,AGENT_LEFT+WAITING",
                "HUMAN_ACTIVE,AGENT_ABSENT,false,false,MESSAGE_ONLY,AGENT_LEFT+NO_AGENT+MESSAGE_SAVED",
                "WAITING_HUMAN,AGENT_ABSENT,true,true,-,~",
                // AI 答不了
                "AI_ACTIVE,AI_FAILED,true,true,WAITING_HUMAN,AI_UNAVAILABLE+WAITING",
                "AI_ACTIVE,AI_FAILED,true,false,MESSAGE_ONLY,AI_UNAVAILABLE+NO_AGENT+MESSAGE_SAVED",
                "HUMAN_ACTIVE,AI_FAILED,false,false,-,~",
                "CLOSED,AI_FAILED,false,false,-,~",
                // 关闭
                "HUMAN_ACTIVE,AGENT_END,false,false,CLOSED,CLOSED",
                "AI_ACTIVE,AGENT_END,false,false,-,~",
                "NEW,BUYER_CLOSE,false,false,CLOSED,CLOSED",
                "HUMAN_ACTIVE,BUYER_CLOSE,false,false,CLOSED,CLOSED",
                "MESSAGE_ONLY,IDLE_TIMEOUT,false,false,CLOSED,CLOSED",
                "AI_ACTIVE,IDLE_TIMEOUT,true,true,CLOSED,CLOSED",
                "WAITING_HUMAN,IDLE_TIMEOUT,true,true,CLOSED,CLOSED",
                "CLOSED,BUYER_CLOSE,false,false,-,~",
                "CLOSED,IDLE_TIMEOUT,false,false,-,~",
            })
    void table(ChatSessionStatus from, Event event, boolean ai, boolean agent, String to, String system) {
        Decision d = ChatRoutingPolicy.decide(input(from, event, ai, agent));
        if ("-".equals(to)) {
            assertThat(d.allowed()).isFalse();
            assertThat(d.to()).isEqualTo(from);
            return;
        }
        assertThat(d.allowed()).isTrue();
        assertThat(d.to()).isEqualTo(ChatSessionStatus.valueOf(to));
        assertThat(d.system().stream().map(Enum::name).toList())
                .isEqualTo(system == null ? List.of() : Arrays.asList(system.split("\\+")));
    }

    /** 不变式：没有可用 AI 绝不进 AI_ACTIVE；没有可用坐席绝不进队列；不允许时状态不变。 */
    @Test
    void invariantsHoldForEveryCombination() {
        Set<String> seen = new HashSet<>();
        for (ChatSessionStatus s : ChatSessionStatus.values()) {
            for (Event e : Event.values()) {
                for (int bits = 0; bits < 32; bits++) {
                    boolean ai = (bits & 1) != 0;
                    boolean agent = (bits & 2) != 0;
                    Input in = flags(input(s, e, ai, agent), (bits & 4) != 0, (bits & 8) != 0);
                    if (e == Event.HANDOFF && (bits & 16) != 0) {
                        in = with(in, ChatHandoffReason.KEYWORD, true, true, 1, 2);
                    }
                    Decision d = ChatRoutingPolicy.decide(in);
                    seen.add(s + ":" + e);
                    if (!d.allowed()) {
                        assertThat(d.to()).isEqualTo(s);
                        assertThat(d.system()).isEmpty();
                        assertThat(d.handoffRequested() || d.showCard() || d.leaveMessage())
                                .isFalse();
                        continue;
                    }
                    if (d.to() == AI_ACTIVE) {
                        assertThat(ai).as("%s %s", s, e).isTrue();
                    }
                    if (d.to() == WAITING_HUMAN && s != WAITING_HUMAN) {
                        assertThat(agent).as("%s %s", s, e).isTrue();
                    }
                    if (in.contactSubmitted()) {
                        assertThat(d.showCard()).isFalse();
                    }
                }
            }
        }
        assertThat(seen).hasSize(ChatSessionStatus.values().length * Event.values().length);
    }

    // ---------------------------------------------------------------- 转人工细则

    @ParameterizedTest
    @EnumSource(
            value = ChatHandoffReason.class,
            names = {"UNRESOLVED", "COMMERCIAL_TERMS", "AI_NEEDS_HUMAN", "KEYWORD"})
    void automaticHandoffQueuesWhenAnAgentIsFreeAndOtherwiseKeepsTheAiAnswering(ChatHandoffReason reason) {
        Decision queued = ChatRoutingPolicy.decide(
                with(input(AI_ACTIVE, Event.HANDOFF, true, true), reason, false, false, null, 3));
        assertThat(queued.to()).isEqualTo(WAITING_HUMAN);
        assertThat(queued.handoffRequested()).isTrue();

        Decision nobody = ChatRoutingPolicy.decide(
                with(input(AI_ACTIVE, Event.HANDOFF, true, false), reason, false, false, null, 3));
        assertThat(nobody.to()).isEqualTo(AI_ACTIVE);
        assertThat(nobody.system()).isEmpty();
        assertThat(nobody.showCard()).isTrue();
        assertThat(nobody.leaveMessage()).isFalse();
    }

    @Test
    void afterAWaitTimeoutOnlyTheBuyerCanAskAgain() {
        Decision timeout = ChatRoutingPolicy.decide(input(WAITING_HUMAN, Event.WAIT_TIMEOUT, true, true));
        assertThat(timeout.holdAuto()).isTrue();

        Input ai = input(AI_ACTIVE, Event.HANDOFF, true, true);
        assertThat(ChatRoutingPolicy.decide(with(ai, ChatHandoffReason.KEYWORD, true, false, 1, 2))
                        .to())
                .isEqualTo(AI_ACTIVE);
        assertThat(ChatRoutingPolicy.decide(with(ai, ChatHandoffReason.BUYER_REQUEST, true, false, 1, 2))
                        .to())
                .isEqualTo(WAITING_HUMAN);
    }

    @Test
    void theContactCardComesBackOnlyAfterFiveRoundsAndNeverOnceSubmitted() {
        Input ai = input(AI_ACTIVE, Event.HANDOFF, true, false);
        ChatHandoffReason r = ChatHandoffReason.COMMERCIAL_TERMS;
        assertThat(ChatRoutingPolicy.decide(with(ai, r, false, false, null, 1)).showCard())
                .isTrue();
        assertThat(ChatRoutingPolicy.decide(with(ai, r, false, false, 3, 7)).showCard())
                .isFalse();
        assertThat(ChatRoutingPolicy.decide(with(ai, r, false, false, 3, 8)).showCard())
                .isTrue();
        assertThat(ChatRoutingPolicy.decide(with(ai, r, false, true, null, 1)).showCard())
                .isFalse();
        // 排上队就不弹
        assertThat(ChatRoutingPolicy.decide(with(input(AI_ACTIVE, Event.HANDOFF, true, true), r, false, false, null, 1))
                        .showCard())
                .isFalse();
        // 只收留言时同样按轮数
        Input msg = input(MESSAGE_ONLY, Event.BUYER_MESSAGE, false, false);
        assertThat(ChatRoutingPolicy.decide(with(msg, null, false, false, 1, 2)).showCard())
                .isFalse();
        assertThat(ChatRoutingPolicy.decide(with(msg, null, false, false, 1, 6)).showCard())
                .isTrue();
    }

    @Test
    void unansweredMessagesAreMarkedForFollowUp() {
        assertThat(ChatRoutingPolicy.decide(input(NEW, Event.BUYER_MESSAGE, false, false))
                        .leaveMessage())
                .isTrue();
        assertThat(ChatRoutingPolicy.decide(input(MESSAGE_ONLY, Event.BUYER_MESSAGE, false, false))
                        .leaveMessage())
                .isTrue();
        assertThat(ChatRoutingPolicy.decide(input(NEW, Event.BUYER_MESSAGE, false, true))
                        .leaveMessage())
                .isFalse();
        for (Event e : List.of(Event.BUYER_CLOSE, Event.IDLE_TIMEOUT)) {
            assertThat(ChatRoutingPolicy.decide(flags(input(HUMAN_ACTIVE, e, false, false), true, true))
                            .leaveMessage())
                    .isTrue();
            assertThat(ChatRoutingPolicy.decide(flags(input(HUMAN_ACTIVE, e, false, false), true, false))
                            .leaveMessage())
                    .isFalse();
        }
        // 坐席自己结束的不算
        assertThat(ChatRoutingPolicy.decide(flags(input(HUMAN_ACTIVE, Event.AGENT_END, false, false), true, true))
                        .leaveMessage())
                .isFalse();
        // 还没说话就转人工：没有留言可跟进
        Decision empty = ChatRoutingPolicy.decide(flags(input(NEW, Event.HANDOFF, false, false), true, false));
        assertThat(empty.leaveMessage()).isFalse();
        assertThat(empty.showCard()).isTrue();
    }

    /** 没有新消息又点一次人工：没有坐席就什么都不重复；有坐席照样进队列。 */
    @Test
    void askingAgainWithoutANewMessageIsSilentUnlessAnAgentIsFree() {
        for (ChatSessionStatus s : List.of(AI_ACTIVE, MESSAGE_ONLY)) {
            Decision again = ChatRoutingPolicy.decide(repeated(input(s, Event.HANDOFF, s == AI_ACTIVE, false)));
            assertThat(again.allowed()).isTrue();
            assertThat(again.to()).isEqualTo(s);
            assertThat(again.system()).isEmpty();
            assertThat(again.handoffRequested() || again.showCard() || again.leaveMessage())
                    .isFalse();
            Decision free = ChatRoutingPolicy.decide(repeated(input(s, Event.HANDOFF, s == AI_ACTIVE, true)));
            assertThat(free.to()).isEqualTo(WAITING_HUMAN);
            assertThat(free.handoffRequested()).isTrue();
        }
    }

    static Input repeated(Input i) {
        return new Input(
                i.status(),
                i.event(),
                i.handoff(),
                i.aiAvailable(),
                i.agentAvailable(),
                i.autoHeld(),
                i.reopenable(),
                i.unanswered(),
                i.messageSaved(),
                true,
                i.contactSubmitted(),
                i.cardRound(),
                i.buyerRounds(),
                i.cardGap());
    }

    @Test
    void theSavedNoticeIsNotRepeatedForEveryMessage() {
        Input i = input(MESSAGE_ONLY, Event.BUYER_MESSAGE, false, false);
        Input again =
                new Input(i.status(), i.event(), null, false, false, false, true, true, true, false, false, 1, 2, 5);
        Decision d = ChatRoutingPolicy.decide(again);
        assertThat(d.system()).isEmpty();
        assertThat(d.leaveMessage()).isTrue();
    }

    @Test
    void aClosedSessionCannotContinueAfterItsWindow() {
        for (Event e : List.of(Event.BUYER_MESSAGE, Event.AGENT_TAKEOVER)) {
            assertThat(ChatRoutingPolicy.decide(flags(input(CLOSED, e, true, true), false, false))
                            .allowed())
                    .isFalse();
        }
    }

    // ---------------------------------------------------------------- “没解决”计数

    @Test
    void unresolvedCounterResetsOnACitedAnswerOrANewTopic() {
        assertThat(ChatRoutingPolicy.unresolvedCount(0, true, false, false)).isEqualTo(1);
        assertThat(ChatRoutingPolicy.unresolvedCount(1, true, false, false)).isEqualTo(2);
        assertThat(ChatRoutingPolicy.unresolvedCount(1, false, false, false)).isEqualTo(1);
        assertThat(ChatRoutingPolicy.unresolvedCount(1, false, true, false)).isZero();
        assertThat(ChatRoutingPolicy.unresolvedCount(1, false, false, true)).isZero();
        assertThat(ChatRoutingPolicy.unresolvedCount(1, true, false, true)).isEqualTo(1);
        assertThat(ChatRoutingPolicy.unresolvedHandoff(1)).isFalse();
        assertThat(ChatRoutingPolicy.unresolvedHandoff(2)).isTrue();
    }

    // ---------------------------------------------------------------- 坐席能做的事

    @ParameterizedTest
    @CsvSource({
        "NEW, false, false, TAKE_OVER",
        "WAITING_HUMAN, false, false, ACCEPT TAKE_OVER",
        "AI_ACTIVE, false, false, TAKE_OVER",
        "MESSAGE_ONLY, false, false, TAKE_OVER",
        "HUMAN_ACTIVE, false, false, ''",
        "HUMAN_ACTIVE, true, false, SEND TRANSFER END",
        "CLOSED, false, true, TAKE_OVER",
        "CLOSED, false, false, ''"
    })
    void agentActionsFollowTheSameDecisions(
            ChatSessionStatus status, boolean mine, boolean reopenable, String expected) {
        List<String> want = expected.isEmpty() ? List.of() : List.of(expected.split(" "));
        assertThat(ChatRoutingPolicy.agentActions(status, mine, reopenable, false).stream()
                        .map(Enum::name))
                .containsExactlyElementsOf(want);
        assertThat(ChatRoutingPolicy.agentActions(status, mine, reopenable, true))
                .contains(ChatAgentAction.CLEAR_FOLLOWUP)
                .hasSize(want.size() + 1);
    }
}
