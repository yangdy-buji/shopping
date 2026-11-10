package com.yuanyuan.cs.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 自动分派候选与高峰档（变更 iteration-5 #492、#493）。 */
class SlaAssignRulesTest {

    private static SlaRules.Agent agent(long id, boolean online, String... skills) {
        return new SlaRules.Agent(new SlaRules.Candidate(id, null, 0), online, Set.of(skills));
    }

    private static List<Long> ids(List<SlaRules.Candidate> c) {
        return c.stream().map(SlaRules.Candidate::staffId).toList();
    }

    @Test
    void onlineAndSkilledComesFirst() {
        List<SlaRules.Agent> a =
                List.of(agent(1, true, "COMPLAINT"), agent(2, true, "INQUIRY"), agent(3, false, "INQUIRY"));
        assertThat(ids(SlaRules.eligible(a, "INQUIRY", true))).containsExactly(2L);
    }

    @Test
    void emptySkillsMeansEverything() {
        List<SlaRules.Agent> a = List.of(agent(1, true), agent(2, true, "COMPLAINT"));
        assertThat(ids(SlaRules.eligible(a, "INQUIRY", true))).containsExactly(1L);
    }

    @Test
    void onlineWithoutTheSkillStillCatchesIt() {
        List<SlaRules.Agent> a = List.of(agent(1, true, "COMPLAINT"), agent(2, false, "INQUIRY"));
        assertThat(ids(SlaRules.eligible(a, "INQUIRY", true))).containsExactly(1L);
    }

    @Test
    void nobodyOnlineLeavesItInTheQueue() {
        List<SlaRules.Agent> a = List.of(agent(1, false), agent(2, false, "INQUIRY"));
        assertThat(SlaRules.eligible(a, "INQUIRY", true)).isEmpty();
    }

    @Test
    void notRequiringOnlineFallsBackToAllMembersPreferringSkill() {
        List<SlaRules.Agent> a = List.of(agent(1, false, "COMPLAINT"), agent(2, false, "INQUIRY"));
        assertThat(ids(SlaRules.eligible(a, "INQUIRY", false))).containsExactly(2L);
        assertThat(ids(SlaRules.eligible(a, "RETURN", false))).containsExactly(1L, 2L);
    }

    @Test
    void notRequiringOnlineStillPrefersOnline() {
        List<SlaRules.Agent> a = List.of(agent(1, true), agent(2, false));
        assertThat(ids(SlaRules.eligible(a, "INQUIRY", false))).containsExactly(1L);
    }

    @Test
    void noMembers() {
        assertThat(SlaRules.eligible(List.of(), "INQUIRY", true)).isEmpty();
    }

    @Test
    void peakMinutesRoundUpAndIgnoreNonsense() {
        assertThat(SlaRules.peakMinutes(10, new BigDecimal("2"))).isEqualTo(20);
        assertThat(SlaRules.peakMinutes(5, new BigDecimal("1.5"))).isEqualTo(8);
        assertThat(SlaRules.peakMinutes(10, BigDecimal.ONE)).isEqualTo(10);
        assertThat(SlaRules.peakMinutes(10, new BigDecimal("0.5"))).isEqualTo(10);
        assertThat(SlaRules.peakMinutes(0, new BigDecimal("2"))).isZero();
        assertThat(SlaRules.peakMinutes(10, null)).isEqualTo(10);
    }
}
