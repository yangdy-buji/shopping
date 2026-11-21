package com.yuanyuan.agent.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.agent.api.ActionLevel;
import com.yuanyuan.agent.domain.ActionPolicyResolver.Policy;
import com.yuanyuan.agent.domain.ActionPolicyResolver.Resolved;
import com.yuanyuan.spi.BizIdentity;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 策略沿业务身份树查找（平台 SPI 计划 N2 验收 ActionPolicyResolverTest；待定 N2-1：整条继承，不按键合并）。 */
class ActionPolicyResolverTest {

    static final BizIdentity DROPSHIP = BizIdentity.of("dropship.self.vsmall.2c");

    @Test
    void childWithoutPolicyTakesTheParentsLevel() {
        Policy self = new Policy(ActionLevel.L2, Map.of("perDay", BigDecimal.TWO), false);
        Resolved r = ActionPolicyResolver.resolve(DROPSHIP, Map.of("self.vsmall.2c", self));
        assertThat(r.level()).isEqualTo(ActionLevel.L2);
        assertThat(r.source()).isEqualTo("self.vsmall.2c");
        assertThat(r.policy().limits()).containsEntry("perDay", BigDecimal.TWO);
    }

    @Test
    void nothingConfiguredOnTheChainIsL0() {
        Resolved r = ActionPolicyResolver.resolve(
                DROPSHIP, Map.of("voucher.self.vsmall.2c", new Policy(ActionLevel.L3, null, false)));
        assertThat(r.level()).isEqualTo(ActionLevel.L0);
        assertThat(r.source()).isNull();
        assertThat(r.policy().limits()).isEmpty();
        assertThat(r.policy().shadow()).isFalse();
    }

    @Test
    void childPolicyOverridesTheParentAsAWhole() {
        Policy parent =
                new Policy(ActionLevel.L2, Map.of("perDay", BigDecimal.TEN, "perProductPerWeek", BigDecimal.ONE), true);
        Policy child = new Policy(ActionLevel.L1, Map.of("perDay", BigDecimal.ONE), false);
        Resolved r = ActionPolicyResolver.resolve(
                DROPSHIP, Map.of("self.vsmall.2c", parent, "dropship.self.vsmall.2c", child, "2c", parent));
        assertThat(r.level()).isEqualTo(ActionLevel.L1);
        assertThat(r.source()).isEqualTo("dropship.self.vsmall.2c");
        // 限额不跨层按键合并：子身份没写 perProductPerWeek 就是不限，不取父身份的
        assertThat(r.policy().limits()).containsOnlyKeys("perDay");
        assertThat(r.policy().shadow()).isFalse();
    }

    @Test
    void rootPolicyAppliesToEveryDescendant() {
        Resolved r = ActionPolicyResolver.resolve(DROPSHIP, Map.of("2c", new Policy(ActionLevel.L1, Map.of(), false)));
        assertThat(r.level()).isEqualTo(ActionLevel.L1);
        assertThat(r.source()).isEqualTo("2c");
    }

    @Test
    void levelCapAndAutomatic() {
        assertThat(ActionLevel.L3.cap(ActionLevel.L1)).isEqualTo(ActionLevel.L1);
        assertThat(ActionLevel.L0.cap(ActionLevel.L1)).isEqualTo(ActionLevel.L0);
        assertThat(ActionLevel.L2.automatic()).isTrue();
        assertThat(ActionLevel.L1.automatic()).isFalse();
    }
}
