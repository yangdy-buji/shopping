package com.yuanyuan.aftersale.domain;

import static com.yuanyuan.aftersale.api.AftersaleStatus.CLOSED;
import static com.yuanyuan.aftersale.api.AftersaleStatus.INTERCEPTING;
import static com.yuanyuan.aftersale.api.AftersaleStatus.INTERVENING;
import static com.yuanyuan.aftersale.api.AftersaleStatus.REFUNDED;
import static com.yuanyuan.aftersale.api.AftersaleStatus.REFUNDING;
import static com.yuanyuan.aftersale.api.AftersaleStatus.REJECTED;
import static com.yuanyuan.aftersale.api.AftersaleStatus.RESHIPPED;
import static com.yuanyuan.aftersale.api.AftersaleStatus.RESHIPPING;
import static com.yuanyuan.aftersale.api.AftersaleStatus.WAIT_BUYER_RETURN;
import static com.yuanyuan.aftersale.api.AftersaleStatus.WAIT_SELLER_AUDIT;
import static com.yuanyuan.aftersale.api.AftersaleStatus.WAIT_SELLER_RECEIVE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.aftersale.api.AftersaleRefundStatus;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.ReturnMethod;
import com.yuanyuan.aftersale.domain.AftersaleActionPolicy.Facts;
import com.yuanyuan.aftersale.domain.TimeoutRules.Rule;
import com.yuanyuan.common.BizException;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** 售后单状态机（迁移表全量对照设计）、可执行动作与节点超时规则。 */
class AftersaleStateMachineTest {

    /** 设计“领域模型 AftersaleStatus.NEXT”。 */
    static final Map<AftersaleStatus, Set<AftersaleStatus>> DESIGN = Map.ofEntries(
            Map.entry(INTERCEPTING, EnumSet.of(REFUNDING, CLOSED)),
            Map.entry(WAIT_SELLER_AUDIT, EnumSet.of(REFUNDING, WAIT_BUYER_RETURN, RESHIPPING, REJECTED, CLOSED)),
            Map.entry(WAIT_BUYER_RETURN, EnumSet.of(WAIT_SELLER_RECEIVE, CLOSED)),
            Map.entry(WAIT_SELLER_RECEIVE, EnumSet.of(REFUNDING, RESHIPPING, REJECTED)),
            Map.entry(REJECTED, EnumSet.of(WAIT_SELLER_AUDIT, INTERVENING, CLOSED)),
            Map.entry(INTERVENING, EnumSet.of(REFUNDING, RESHIPPING, CLOSED)),
            Map.entry(REFUNDING, EnumSet.of(REFUNDED)),
            Map.entry(RESHIPPING, EnumSet.of(RESHIPPED, REFUNDING)),
            Map.entry(REFUNDED, EnumSet.noneOf(AftersaleStatus.class)),
            Map.entry(RESHIPPED, EnumSet.noneOf(AftersaleStatus.class)),
            Map.entry(CLOSED, EnumSet.noneOf(AftersaleStatus.class)));

    @ParameterizedTest
    @EnumSource(AftersaleStatus.class)
    void transitionsMatchDesign(AftersaleStatus from) {
        for (AftersaleStatus to : AftersaleStatus.values()) {
            boolean allowed = DESIGN.get(from).contains(to);
            assertThat(AftersaleTransitions.canMove(from, to))
                    .as(from + " -> " + to)
                    .isEqualTo(allowed);
            if (allowed) {
                assertThatCode(() -> AftersaleTransitions.check(from, to)).doesNotThrowAnyException();
            } else {
                assertThatThrownBy(() -> AftersaleTransitions.check(from, to))
                        .isInstanceOf(BizException.class)
                        .hasFieldOrPropertyWithValue("code", "AFTERSALE_STATE_INVALID");
            }
        }
        assertThat(AftersaleTransitions.isFinal(from))
                .isEqualTo(DESIGN.get(from).isEmpty());
    }

    @Test
    void require() {
        assertThatCode(() -> AftersaleTransitions.require(REFUNDING, WAIT_SELLER_AUDIT, REFUNDING))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> AftersaleTransitions.require(CLOSED, WAIT_SELLER_AUDIT))
                .isInstanceOf(BizException.class);
    }

    static Facts facts(
            AftersaleStatus s,
            String sub,
            ReturnMethod m,
            AftersaleRefundStatus rs,
            boolean label,
            boolean inspected,
            boolean onScan,
            boolean dispute) {
        return new Facts(s, sub, AftersaleType.RETURN_REFUND, m, rs, label, inspected, onScan, dispute);
    }

    @Test
    void buyerActions() {
        assertThat(AftersaleActionPolicy.buyer(
                        facts(WAIT_SELLER_AUDIT, "POLICY_REVIEW", null, null, false, false, false, false)))
                .containsExactly("CANCEL", "MODIFY", "ESCALATE");
        assertThat(AftersaleActionPolicy.buyer(
                        facts(WAIT_SELLER_AUDIT, "LOST_CHOICE", null, null, false, false, false, false)))
                .containsExactly("CHOOSE_RESOLUTION");
        // 退回发件人地址原因（变更 iteration-4 #382）：选择改地址重发或退款，也可联系客服
        assertThat(AftersaleActionPolicy.buyer(
                        facts(WAIT_SELLER_AUDIT, "RTS_CHOICE", null, null, false, false, false, false)))
                .containsExactly("CHOOSE_REDELIVERY", "ESCALATE");
        assertThat(new com.yuanyuan.aftersale.api.AftersaleBuyerApi.RedeliveryAddress(
                                "Ann Buyer", "9 New St", "Apt 2", "Austin", "TX", "78701", "US", "+15125550100")
                        .toString())
                .doesNotContain("Ann", "New St", "Austin", "78701", "5550100")
                .contains("state=TX", "zip=787**");
        assertThat(AftersaleActionPolicy.buyer(
                        facts(WAIT_BUYER_RETURN, "*", ReturnMethod.PREPAID_LABEL, null, true, false, false, false)))
                .containsExactly("CANCEL", "DOWNLOAD_LABEL", "SUBMIT_RETURN");
        assertThat(AftersaleActionPolicy.buyer(
                        facts(WAIT_BUYER_RETURN, "*", ReturnMethod.RETURNLESS, null, false, false, false, false)))
                .containsExactly("CANCEL");
        assertThat(AftersaleActionPolicy.buyer(facts(
                        WAIT_SELLER_RECEIVE,
                        "IN_TRANSIT",
                        ReturnMethod.PREPAID_LABEL,
                        null,
                        true,
                        false,
                        false,
                        false)))
                .containsExactly("DOWNLOAD_LABEL", "ESCALATE");
        assertThat(AftersaleActionPolicy.buyer(facts(
                        WAIT_SELLER_RECEIVE, "IN_TRANSIT", ReturnMethod.BUYER_SELF, null, false, false, false, false)))
                .containsExactly("ESCALATE");
        assertThat(AftersaleActionPolicy.buyer(facts(REJECTED, "*", null, null, false, false, false, false)))
                .containsExactly("CANCEL", "MODIFY", "ESCALATE");
        assertThat(AftersaleActionPolicy.buyer(facts(REFUNDING, "*", null, null, false, false, false, false)))
                .containsExactly("ESCALATE");
        assertThat(AftersaleActionPolicy.buyer(facts(INTERCEPTING, "*", null, null, false, false, false, false)))
                .isEmpty();
        assertThat(AftersaleActionPolicy.buyer(facts(REFUNDED, "*", null, null, false, false, false, false)))
                .isEmpty();
    }

    @Test
    void sellerActions() {
        assertThat(AftersaleActionPolicy.seller(facts(WAIT_SELLER_AUDIT, "*", null, null, false, false, false, false)))
                .containsExactly("APPROVE", "REJECT", "NEGOTIATE");
        assertThat(AftersaleActionPolicy.seller(facts(WAIT_SELLER_AUDIT, "*", null, null, false, false, false, true)))
                .containsExactly("REJECT", "NEGOTIATE");
        assertThat(AftersaleActionPolicy.seller(
                        facts(WAIT_SELLER_RECEIVE, "*", null, null, false, false, false, false)))
                .containsExactly("INSPECT", "NEGOTIATE");
        assertThat(AftersaleActionPolicy.seller(
                        facts(REFUNDING, "*", null, AftersaleRefundStatus.FAILED, false, false, true, false)))
                .containsExactly("RETRY_REFUND", "INSPECT", "NEGOTIATE");
        assertThat(AftersaleActionPolicy.seller(
                        facts(REFUNDING, "*", null, AftersaleRefundStatus.OFFLINE_PENDING, false, true, true, true)))
                .containsExactly("NEGOTIATE");
        assertThat(AftersaleActionPolicy.seller(
                        facts(REFUNDING, "*", null, AftersaleRefundStatus.PROCESSING, false, false, false, false)))
                .containsExactly("NEGOTIATE");
        assertThat(AftersaleActionPolicy.seller(facts(REFUNDED, "*", null, null, false, false, true, false)))
                .containsExactly("INSPECT");
        assertThat(AftersaleActionPolicy.seller(facts(REFUNDED, "*", null, null, false, true, true, false)))
                .isEmpty();
        assertThat(AftersaleActionPolicy.seller(facts(INTERCEPTING, "*", null, null, false, false, false, false)))
                .containsExactly("NEGOTIATE");
        assertThat(AftersaleActionPolicy.seller(facts(CLOSED, "*", null, null, false, false, false, false)))
                .isEmpty();
        assertThatThrownBy(() -> AftersaleActionPolicy.require(List.of("CANCEL"), "MODIFY"))
                .isInstanceOf(BizException.class);
        assertThatCode(() -> AftersaleActionPolicy.require(List.of("CANCEL"), "CANCEL"))
                .doesNotThrowAnyException();
    }

    @Test
    void timeoutRuleMatchingPrefersExactSubNodeThenType() {
        List<Rule> rules = List.of(
                new Rule("*", "WAIT_SELLER_AUDIT", "*", 1440, "ALERT"),
                new Rule("*", "WAIT_SELLER_AUDIT", "LOST_CHOICE", 4320, "AUTO_APPROVE"),
                new Rule("RESHIP", "WAIT_SELLER_AUDIT", "*", 60, "CLOSE"),
                new Rule("*", "WAIT_SELLER_RECEIVE", "RECEIVED", 4320, "AUTO_INSPECT_PASS"));
        assertThat(TimeoutRules.match(rules, "RETURN_REFUND", "WAIT_SELLER_AUDIT", "POLICY_REVIEW"))
                .get()
                .extracting(Rule::action)
                .isEqualTo("ALERT");
        assertThat(TimeoutRules.match(rules, "RESHIP", "WAIT_SELLER_AUDIT", "POLICY_REVIEW"))
                .get()
                .extracting(Rule::action)
                .isEqualTo("CLOSE");
        assertThat(TimeoutRules.match(rules, "RESHIP", "WAIT_SELLER_AUDIT", "LOST_CHOICE"))
                .get()
                .extracting(Rule::action)
                .isEqualTo("AUTO_APPROVE");
        assertThat(TimeoutRules.match(rules, "RETURN_REFUND", "WAIT_SELLER_RECEIVE", "IN_TRANSIT"))
                .isEmpty();
        assertThat(TimeoutRules.match(rules, "RETURN_REFUND", "REFUNDING", "*")).isEmpty();
    }

    @Test
    void deadlinesAndWorkingDays() {
        Instant friday = ZonedDateTime.parse("2026-11-06T10:00:00-08:00[America/Los_Angeles]")
                .toInstant();
        Instant due = TimeoutRules.deadline(new Rule("*", "WAIT_SELLER_RECEIVE", "RECEIVED", 4320, "X"), friday);
        ZonedDateTime z = due.atZone(ReturnPolicyEngine.BUSINESS_ZONE);
        assertThat(z.getDayOfWeek()).isEqualTo(DayOfWeek.WEDNESDAY); // 跳过周末
        assertThat(z.getHour()).isEqualTo(10);
        assertThat(TimeoutRules.deadline(new Rule("*", "INTERCEPTING", "*", 120, "X"), friday))
                .isEqualTo(friday.plusSeconds(7200));
        assertThat(TimeoutRules.deadline(new Rule("*", "WAIT_SELLER_RECEIVE", "RECEIVED", 10, "X"), friday))
                .isEqualTo(TimeoutRules.plusWorkingDays(friday, 1));
    }
}
