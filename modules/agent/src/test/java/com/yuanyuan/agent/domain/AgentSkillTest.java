package com.yuanyuan.agent.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 技能 ↔ 动作映射（platform-spi #918：供应链分诊同时产出重试与换源）。 */
class AgentSkillTest {

    @Test
    void supplyTriageProducesBothRetryAndSwitchSource() {
        assertThat(AgentSkill.SUPPLY_TRIAGE.actionCodes())
                .containsExactly("supply.exception.retry", "supply.exception.switch-source");
        assertThat(AgentSkill.forAction("supply.exception.retry")).contains(AgentSkill.SUPPLY_TRIAGE);
        assertThat(AgentSkill.forAction("supply.exception.switch-source")).contains(AgentSkill.SUPPLY_TRIAGE);
        assertThat(AgentSkill.forAction("pricing.follow-cost")).isEmpty();
    }

    @Test
    void everyActionCodeBelongsToOneSkillAndThePrimaryComesFirst() {
        Set<String> seen = new HashSet<>();
        for (AgentSkill s : AgentSkill.values()) {
            assertThat(s.actionCodes().getFirst()).isEqualTo(s.actionCode());
            for (String a : s.actionCodes()) {
                assertThat(seen.add(a)).as("动作 %s 只属于一个技能", a).isTrue();
            }
        }
    }
}
