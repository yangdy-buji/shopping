package com.yuanyuan.b2b.domain;

import static com.yuanyuan.b2b.api.OpportunityStatus.FOLLOWING;
import static com.yuanyuan.b2b.api.OpportunityStatus.INVALID;
import static com.yuanyuan.b2b.api.OpportunityStatus.LOST;
import static com.yuanyuan.b2b.api.OpportunityStatus.NEGOTIATING;
import static com.yuanyuan.b2b.api.OpportunityStatus.NEW;
import static com.yuanyuan.b2b.api.OpportunityStatus.QUOTED;
import static com.yuanyuan.b2b.api.OpportunityStatus.SAMPLING;
import static com.yuanyuan.b2b.api.OpportunityStatus.WON;
import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.b2b.api.OpportunityAction;
import com.yuanyuan.b2b.api.OpportunityStatus;
import com.yuanyuan.b2b.api.OpportunityStatus.BuyerStatus;
import com.yuanyuan.b2b.domain.OpportunityActionPolicy.Ownership;
import java.util.EnumMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 商机状态机全表（设计 22-B2B 贸易站 §5.3）。 */
class OpportunityActionPolicyTest {

    /** 每个状态业务员能去的地方，逐格写死。 */
    static final Map<OpportunityStatus, Set<OpportunityStatus>> SALESMAN = new EnumMap<>(Map.of(
            NEW, Set.of(FOLLOWING, QUOTED, SAMPLING, NEGOTIATING, WON, LOST, INVALID),
            FOLLOWING, Set.of(QUOTED, SAMPLING, NEGOTIATING, WON, LOST, INVALID),
            QUOTED, Set.of(SAMPLING, NEGOTIATING, WON, LOST, INVALID),
            SAMPLING, Set.of(NEGOTIATING, WON, LOST, INVALID),
            NEGOTIATING, Set.of(WON, LOST, INVALID),
            WON, Set.of(),
            LOST, Set.of(),
            INVALID, Set.of()));

    @Test
    void everyTransitionMatchesTheTable() {
        for (OpportunityStatus from : OpportunityStatus.values()) {
            for (OpportunityStatus to : OpportunityStatus.values()) {
                boolean salesman = SALESMAN.get(from).contains(to);
                boolean lead = salesman || (from.closed() && to == FOLLOWING);
                assertThat(OpportunityActionPolicy.canMove(from, to, false))
                        .as("salesman %s -> %s", from, to)
                        .isEqualTo(salesman);
                assertThat(OpportunityActionPolicy.canMove(from, to, true))
                        .as("lead %s -> %s", from, to)
                        .isEqualTo(lead);
            }
            assertThat(OpportunityActionPolicy.targets(from, false))
                    .containsExactlyInAnyOrderElementsOf(SALESMAN.get(from));
        }
        assertThat(OpportunityActionPolicy.canMove(null, NEW, true)).isFalse();
        assertThat(OpportunityActionPolicy.canMove(NEW, null, true)).isFalse();
    }

    @Test
    void onlyLosingAndInvalidatingNeedAReason() {
        for (OpportunityStatus s : OpportunityStatus.values()) {
            assertThat(OpportunityActionPolicy.reasonRequired(s)).isEqualTo(s == LOST || s == INVALID);
        }
    }

    @Test
    void sendingAQuoteOnlyMovesForwardToQuoted() {
        assertThat(OpportunityActionPolicy.afterQuoteSent(NEW)).isEqualTo(QUOTED);
        assertThat(OpportunityActionPolicy.afterQuoteSent(FOLLOWING)).isEqualTo(QUOTED);
        for (OpportunityStatus s : Set.of(QUOTED, SAMPLING, NEGOTIATING, WON, LOST, INVALID)) {
            assertThat(OpportunityActionPolicy.afterQuoteSent(s)).isEqualTo(s);
        }
    }

    @Test
    void actionsFollowTheSameRules() {
        for (OpportunityStatus s : OpportunityStatus.values()) {
            for (boolean lead : new boolean[] {false, true}) {
                Set<OpportunityAction> a = OpportunityActionPolicy.actions(s, lead);
                assertThat(a).as("%s lead=%s", s, lead).contains(OpportunityAction.NOTE);
                assertThat(a.contains(OpportunityAction.LOSE))
                        .isEqualTo(OpportunityActionPolicy.canMove(s, LOST, lead));
                assertThat(a.contains(OpportunityAction.INVALIDATE))
                        .isEqualTo(OpportunityActionPolicy.canMove(s, INVALID, lead));
                assertThat(a.contains(OpportunityAction.ADVANCE)).isEqualTo(!s.closed());
                assertThat(a.contains(OpportunityAction.QUOTE)).isEqualTo(!s.closed());
                assertThat(a.contains(OpportunityAction.TRANSFER)).isEqualTo(!s.closed());
                assertThat(a.contains(OpportunityAction.SCHEDULE_FOLLOW_UP)).isEqualTo(!s.closed());
                assertThat(a.contains(OpportunityAction.REOPEN)).isEqualTo(lead && s.closed());
                assertThat(a.contains(OpportunityAction.MERGE)).isEqualTo(lead && !s.closed());
                assertThat(OpportunityActionPolicy.actions(s, lead, true)).isEmpty();
            }
        }
    }

    @Test
    void buyersSeeOnlyFourStates() {
        assertThat(NEW.buyerStatus(false)).isEqualTo(BuyerStatus.RECEIVED);
        assertThat(FOLLOWING.buyerStatus(false)).isEqualTo(BuyerStatus.IN_PROGRESS);
        // 商机不经发送报价推进到 QUOTED：没有报价可看，不能告诉买家“已报价”
        assertThat(QUOTED.buyerStatus(false)).isEqualTo(BuyerStatus.IN_PROGRESS);
        assertThat(NEGOTIATING.buyerStatus(true)).isEqualTo(BuyerStatus.QUOTED);
        assertThat(NEW.buyerStatus(true)).isEqualTo(BuyerStatus.QUOTED);
        for (OpportunityStatus s : Set.of(WON, LOST, INVALID)) {
            assertThat(s.buyerStatus(true)).isEqualTo(BuyerStatus.CLOSED);
        }
    }

    @Test
    void ownershipDecidesWhatAnAccountCanDo() {
        for (OpportunityStatus s : OpportunityStatus.values()) {
            // 业务员看不到别人的；未分派的只能领取（关闭的什么都不能做）；自己的同基本规则
            assertThat(OpportunityActionPolicy.actions(s, false, false, Ownership.OTHERS))
                    .isEmpty();
            assertThat(OpportunityActionPolicy.actions(s, false, false, Ownership.UNASSIGNED))
                    .isEqualTo(s.closed() ? Set.of() : Set.of(OpportunityAction.CLAIM));
            assertThat(OpportunityActionPolicy.actions(s, false, false, Ownership.MINE))
                    .isEqualTo(OpportunityActionPolicy.actions(s, false));
            // 主管对谁的都一样，未分派的多一个领取
            assertThat(OpportunityActionPolicy.actions(s, true, false, Ownership.OTHERS))
                    .isEqualTo(OpportunityActionPolicy.actions(s, true))
                    .isEqualTo(OpportunityActionPolicy.actions(s, true, false, Ownership.MINE));
            assertThat(OpportunityActionPolicy.actions(s, true, false, Ownership.UNASSIGNED)
                            .contains(OpportunityAction.CLAIM))
                    .isEqualTo(!s.closed());
            for (Ownership o : Ownership.values()) {
                assertThat(OpportunityActionPolicy.actions(s, true, true, o)).isEmpty();
            }
        }
        assertThat(OpportunityActionPolicy.ownership(null, 7L)).isEqualTo(Ownership.UNASSIGNED);
        assertThat(OpportunityActionPolicy.ownership(7L, 7L)).isEqualTo(Ownership.MINE);
        assertThat(OpportunityActionPolicy.ownership(8L, 7L)).isEqualTo(Ownership.OTHERS);
        assertThat(OpportunityActionPolicy.visible(Ownership.OTHERS, false)).isFalse();
        assertThat(OpportunityActionPolicy.visible(Ownership.OTHERS, true)).isTrue();
    }

    @Test
    void everyMoveHasAnActionThatIsOffered() {
        for (OpportunityStatus from : OpportunityStatus.values()) {
            for (boolean lead : new boolean[] {false, true}) {
                for (OpportunityStatus to : OpportunityActionPolicy.targets(from, lead)) {
                    assertThat(OpportunityActionPolicy.actions(from, lead))
                            .as("%s -> %s lead=%s", from, to, lead)
                            .contains(OpportunityActionPolicy.actionOf(from, to));
                }
            }
        }
    }

    @Test
    void wonOrAlreadyMergedOpportunitiesCannotBeMergedAway() {
        for (OpportunityStatus s : OpportunityStatus.values()) {
            assertThat(OpportunityActionPolicy.canBeMergedAway(s, false)).isEqualTo(s != WON);
            assertThat(OpportunityActionPolicy.canBeMergedAway(s, true)).isFalse();
        }
    }
}
