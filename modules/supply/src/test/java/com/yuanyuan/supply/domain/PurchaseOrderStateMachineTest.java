package com.yuanyuan.supply.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 采购单状态机（卡 S3 验收）：状态图 12 条边 + 补充 5 条（待定 S3-2）各一例允许；每个状态枚举全部不允许的目标断言被拒（全组合表）。
 */
class PurchaseOrderStateMachineTest {

    static final PurchaseOrderStatus P = PurchaseOrderStatus.PENDING;
    static final PurchaseOrderStatus SUB = PurchaseOrderStatus.SUBMITTING;
    static final PurchaseOrderStatus AP = PurchaseOrderStatus.AWAITING_PAYMENT;
    static final PurchaseOrderStatus AF = PurchaseOrderStatus.AWAITING_FUNDS;
    static final PurchaseOrderStatus NA = PurchaseOrderStatus.NEEDS_ACTION;
    static final PurchaseOrderStatus ACC = PurchaseOrderStatus.ACCEPTED;
    static final PurchaseOrderStatus IF = PurchaseOrderStatus.IN_FULFILLMENT;
    static final PurchaseOrderStatus SH = PurchaseOrderStatus.SHIPPED;
    static final PurchaseOrderStatus DL = PurchaseOrderStatus.DELIVERED;
    static final PurchaseOrderStatus CA = PurchaseOrderStatus.CANCELLED;
    static final PurchaseOrderStatus RJ = PurchaseOrderStatus.REJECTED;

    /** 状态图（supply-po-state-machine.jsx）的 12 条边。 */
    static Stream<Arguments> diagramEdges() {
        return Stream.of(
                Arguments.of(P, SUB),
                Arguments.of(SUB, AP),
                Arguments.of(AP, ACC),
                Arguments.of(ACC, IF),
                Arguments.of(IF, SH),
                Arguments.of(SH, DL),
                Arguments.of(P, CA),
                Arguments.of(SUB, NA),
                Arguments.of(NA, SUB),
                Arguments.of(NA, CA),
                Arguments.of(AP, AF),
                Arguments.of(AF, AP));
    }

    /** 卡 S3 步骤 3 补充的 5 条。 */
    static Stream<Arguments> supplementaryEdges() {
        return Stream.of(
                Arguments.of(SUB, ACC),
                Arguments.of(SUB, RJ),
                Arguments.of(AP, CA),
                Arguments.of(ACC, CA),
                Arguments.of(IF, CA));
    }

    static List<Arguments> allowed() {
        List<Arguments> all = new ArrayList<>(diagramEdges().toList());
        all.addAll(supplementaryEdges().toList());
        return all;
    }

    @ParameterizedTest(name = "图内 {0} → {1}")
    @MethodSource("diagramEdges")
    void diagramEdgeIsAllowed(PurchaseOrderStatus from, PurchaseOrderStatus to) {
        assertThat(PurchaseOrderTransitions.allowed(from, to)).isTrue();
        assertThatCode(() -> PurchaseOrderTransitions.check(from, to)).doesNotThrowAnyException();
    }

    @ParameterizedTest(name = "补充 {0} → {1}")
    @MethodSource("supplementaryEdges")
    void supplementaryEdgeIsAllowed(PurchaseOrderStatus from, PurchaseOrderStatus to) {
        assertThat(PurchaseOrderTransitions.allowed(from, to)).isTrue();
        assertThatCode(() -> PurchaseOrderTransitions.check(from, to)).doesNotThrowAnyException();
    }

    @Test
    void exactlySeventeenEdgesAndTheTableMatchesThem() {
        assertThat(PurchaseOrderTransitions.EDGES).hasSize(17);
        assertThat(PurchaseOrderTransitions.EDGES.stream().filter(e -> !e.supplementary()))
                .hasSize(12);
        Set<String> declared = new java.util.HashSet<>();
        PurchaseOrderTransitions.EDGES.forEach(e -> declared.add(e.from() + ">" + e.to()));
        Set<String> expected = new java.util.HashSet<>();
        allowed().forEach(a -> expected.add(a.get()[0] + ">" + a.get()[1]));
        assertThat(declared).isEqualTo(expected);
    }

    /** 全组合：11 × 11 中除 17 条允许的边外全部被拒（含自环）。 */
    static Stream<Arguments> disallowed() {
        Set<String> ok = new java.util.HashSet<>();
        allowed().forEach(a -> ok.add(a.get()[0] + ">" + a.get()[1]));
        List<Arguments> out = new ArrayList<>();
        for (PurchaseOrderStatus from : PurchaseOrderStatus.values()) {
            for (PurchaseOrderStatus to : PurchaseOrderStatus.values()) {
                if (!ok.contains(from + ">" + to)) {
                    out.add(Arguments.of(from, to));
                }
            }
        }
        return out.stream();
    }

    @ParameterizedTest(name = "拒绝 {0} → {1}")
    @MethodSource("disallowed")
    void everyOtherTransitionIsRejected(PurchaseOrderStatus from, PurchaseOrderStatus to) {
        assertThat(PurchaseOrderTransitions.allowed(from, to)).isFalse();
        assertThatThrownBy(() -> PurchaseOrderTransitions.check(from, to))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).code()).isEqualTo("SUP_PO_ILLEGAL_TRANSITION"));
    }

    @Test
    void combinationTableCoversAllPairs() {
        int n = PurchaseOrderStatus.values().length;
        assertThat(disallowed().count() + allowed().size()).isEqualTo((long) n * n);
    }

    @Test
    void terminalStatesHaveNoOutgoingEdges() {
        for (PurchaseOrderStatus s : EnumSet.of(DL, CA, RJ)) {
            assertThat(s.terminal()).isTrue();
            assertThat(PurchaseOrderTransitions.targets(s)).isEmpty();
        }
        assertThat(EnumSet.allOf(PurchaseOrderStatus.class).stream().filter(PurchaseOrderStatus::terminal))
                .containsExactlyInAnyOrder(DL, CA, RJ);
    }
}
