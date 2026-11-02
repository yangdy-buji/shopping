package com.yuanyuan.cs.domain;

import static com.yuanyuan.cs.api.CaseStatus.ASSIGNED;
import static com.yuanyuan.cs.api.CaseStatus.CLOSED;
import static com.yuanyuan.cs.api.CaseStatus.NEW;
import static com.yuanyuan.cs.api.CaseStatus.REOPENED;
import static com.yuanyuan.cs.api.CaseStatus.RESOLVED;
import static com.yuanyuan.cs.api.CaseStatus.WAIT_INTERNAL;
import static com.yuanyuan.cs.api.CaseStatus.WAIT_REQUESTER;
import static com.yuanyuan.cs.api.CaseStatus.WAIT_SELLER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.cs.api.CaseStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 工单状态机（设计 §2 CaseStatus.NEXT）与可执行动作（展示与执行同一判定）。 */
class CaseStateTest {

    static final Instant NOW = Instant.parse("2026-12-10T18:00:00Z");

    @Test
    void transitionTableMatchesDesign() {
        assertThat(CaseTransitions.canMoveTo(NEW, ASSIGNED)).isTrue();
        assertThat(CaseTransitions.canMoveTo(NEW, RESOLVED)).isTrue();
        assertThat(CaseTransitions.canMoveTo(NEW, CLOSED)).isTrue();
        assertThat(CaseTransitions.canMoveTo(NEW, WAIT_REQUESTER)).isFalse();
        assertThat(CaseTransitions.canMoveTo(ASSIGNED, ASSIGNED)).isTrue();
        assertThat(CaseTransitions.canMoveTo(ASSIGNED, CLOSED)).isFalse();
        assertThat(CaseTransitions.canMoveTo(WAIT_REQUESTER, CLOSED)).isTrue();
        assertThat(CaseTransitions.canMoveTo(WAIT_REQUESTER, RESOLVED)).isFalse();
        assertThat(CaseTransitions.canMoveTo(WAIT_SELLER, RESOLVED)).isTrue();
        assertThat(CaseTransitions.canMoveTo(WAIT_INTERNAL, ASSIGNED)).isTrue();
        assertThat(CaseTransitions.canMoveTo(RESOLVED, REOPENED)).isTrue();
        assertThat(CaseTransitions.canMoveTo(RESOLVED, ASSIGNED)).isFalse();
        assertThat(CaseTransitions.canMoveTo(REOPENED, ASSIGNED)).isTrue();
        assertThat(CaseTransitions.canMoveTo(REOPENED, RESOLVED)).isFalse();
        for (CaseStatus s : CaseStatus.values()) {
            assertThat(CaseTransitions.canMoveTo(CLOSED, s)).isFalse();
        }
        assertThatThrownBy(() -> CaseTransitions.require(CLOSED, ASSIGNED))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("CS_CASE_STATE");
        CaseTransitions.require(NEW, ASSIGNED);
    }

    @Test
    void slaPausesOnlyWhileWaitingForRequester() {
        for (CaseStatus s : CaseStatus.values()) {
            assertThat(CaseTransitions.pausesSla(s)).isEqualTo(s == WAIT_REQUESTER);
        }
        assertThat(CaseTransitions.isOpen(RESOLVED)).isFalse();
        assertThat(CaseTransitions.isOpen(CLOSED)).isFalse();
        assertThat(CaseTransitions.isOpen(REOPENED)).isTrue();
    }

    @Test
    void pathWalksOnlyLegalTransitions() {
        assertThat(CaseTransitions.pathTo(NEW, CLOSED)).containsExactly(CLOSED);
        assertThat(CaseTransitions.pathTo(ASSIGNED, RESOLVED)).containsExactly(RESOLVED);
        assertThat(CaseTransitions.pathTo(WAIT_REQUESTER, CLOSED)).containsExactly(CLOSED);
        assertThat(CaseTransitions.pathTo(REOPENED, RESOLVED)).containsExactly(ASSIGNED, RESOLVED);
        assertThat(CaseTransitions.pathTo(WAIT_REQUESTER, RESOLVED)).containsExactly(ASSIGNED, RESOLVED);
        assertThat(CaseTransitions.pathTo(CLOSED, RESOLVED)).isEmpty();
        assertThat(CaseTransitions.pathTo(ASSIGNED, ASSIGNED)).isEmpty();
    }

    @Test
    void opsActionsFollowStatus() {
        assertThat(CaseActionPolicy.opsActions(NEW, null, NOW))
                .contains("ASSIGN", "TRANSFER", "NOTE", "REPLY", "RESOLVE", "CLOSE", "COMPENSATE", "LINK_ORDER")
                .doesNotContain("WAIT_REQUESTER", "REOPEN");
        assertThat(CaseActionPolicy.opsActions(ASSIGNED, null, NOW))
                .contains("WAIT_REQUESTER", "WAIT_INTERNAL", "RESOLVE")
                .doesNotContain("CLOSE");
        assertThat(CaseActionPolicy.opsActions(WAIT_REQUESTER, null, NOW))
                .contains("ASSIGN", "CLOSE")
                .doesNotContain("COMPENSATE", "RESOLVE");
        assertThat(CaseActionPolicy.opsActions(REOPENED, null, NOW))
                .contains("ASSIGN")
                .doesNotContain("TRANSFER");
        assertThat(CaseActionPolicy.opsActions(RESOLVED, NOW.minus(Duration.ofDays(1)), NOW))
                .contains("REOPEN", "CLOSE", "NOTE")
                .doesNotContain("REPLY", "COMPENSATE");
        assertThat(CaseActionPolicy.opsActions(RESOLVED, NOW.minus(Duration.ofDays(8)), NOW))
                .doesNotContain("REOPEN");
        assertThat(CaseActionPolicy.opsActions(CLOSED, NOW, NOW)).isEmpty();
    }

    @Test
    void buyerActionsAndWindow() {
        assertThat(CaseActionPolicy.buyerActions(ASSIGNED, null, false, NOW)).containsExactly("REPLY", "WITHDRAW");
        Instant resolved = NOW.minus(Duration.ofDays(7));
        assertThat(CaseActionPolicy.buyerActions(RESOLVED, resolved, false, NOW))
                .containsExactly("REPLY", "RATE");
        assertThat(CaseActionPolicy.buyerActions(RESOLVED, resolved, true, NOW)).containsExactly("REPLY");
        assertThat(CaseActionPolicy.buyerActions(CLOSED, resolved, false, NOW)).containsExactly("RATE");
        assertThat(CaseActionPolicy.buyerActions(RESOLVED, resolved.minusMillis(1), false, NOW))
                .isEmpty();
    }

    @Test
    void requireRejectsWithWindowOrStateCode() {
        Instant old = NOW.minus(Duration.ofDays(30));
        assertThatThrownBy(() -> CaseActionPolicy.requireOps("REOPEN", RESOLVED, old, NOW))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("CS_WINDOW_CLOSED");
        assertThatThrownBy(() -> CaseActionPolicy.requireBuyer("RATE", CLOSED, old, false, NOW))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("CS_WINDOW_CLOSED");
        assertThatThrownBy(() -> CaseActionPolicy.requireBuyer("REPLY", CLOSED, old, false, NOW))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("CS_WINDOW_CLOSED");
        assertThatThrownBy(() -> CaseActionPolicy.requireOps("RESOLVE", WAIT_REQUESTER, null, NOW))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("CS_CASE_STATE");
        assertThatThrownBy(() -> CaseActionPolicy.requireBuyer("WITHDRAW", RESOLVED, NOW, false, NOW))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("CS_CASE_STATE");
        CaseActionPolicy.requireOps("ASSIGN", NEW, null, NOW);
        CaseActionPolicy.requireBuyer("REPLY", NEW, null, false, NOW);
        assertThat(List.of(CaseStatus.values())).hasSize(8);
    }
}
