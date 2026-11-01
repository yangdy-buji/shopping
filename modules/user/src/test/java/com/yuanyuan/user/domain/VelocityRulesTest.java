package com.yuanyuan.user.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.user.api.RiskApi.RiskScene;
import com.yuanyuan.user.api.RiskApi.RiskVerdict;
import com.yuanyuan.user.domain.VelocityRules.Rule;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class VelocityRulesTest {

    @Test
    void defaultsKeepIteration1OtpIpLimit() {
        assertThat(VelocityRules.DEFAULTS.get(RiskScene.SEND_OTP)).contains(new Rule("IP", "1h", 20, null));
        assertThat(VelocityRules.DEFAULTS.get(RiskScene.CONFIRM_PAYMENT)).isEmpty();
        assertThat(VelocityRules.configKey(RiskScene.SIGN_UP)).isEqualTo("velocity.SIGN_UP");
    }

    @Test
    void verdictUsesStrictlyGreaterThanThreshold() {
        Rule r = new Rule("IP", "1h", 2, 4);
        assertThat(VelocityRules.verdict(r, 2)).isNull();
        assertThat(VelocityRules.verdict(r, 3)).isEqualTo(RiskVerdict.CHALLENGE);
        assertThat(VelocityRules.verdict(r, 5)).isEqualTo(RiskVerdict.BLOCK);
        assertThat(VelocityRules.verdict(new Rule("IP", "1m", null, 1), 2)).isEqualTo(RiskVerdict.BLOCK);
        assertThat(VelocityRules.max(null, RiskVerdict.ALLOW)).isEqualTo(RiskVerdict.ALLOW);
        assertThat(VelocityRules.max(RiskVerdict.BLOCK, null)).isEqualTo(RiskVerdict.BLOCK);
        assertThat(VelocityRules.max(RiskVerdict.CHALLENGE, RiskVerdict.BLOCK)).isEqualTo(RiskVerdict.BLOCK);
        assertThat(VelocityRules.max(RiskVerdict.CHALLENGE, RiskVerdict.ALLOW)).isEqualTo(RiskVerdict.CHALLENGE);
    }

    @Test
    void bucketsAlignToEpoch() {
        Rule hour = new Rule("IP", "1h", 1, null);
        assertThat(VelocityRules.bucket(hour, 3_600_000L * 5 + 10)).isEqualTo(5);
    }

    @Test
    void parsesAndRoundTrips() {
        Map<String, Object> raw =
                Map.of("rules", List.of(Map.of("dim", "DEVICE", "window", "24h", "challengeAt", 3, "blockAt", 9)));
        List<Rule> rules = VelocityRules.parse(raw);
        assertThat(rules).containsExactly(new Rule("DEVICE", "24h", 3, 9));
        assertThat(VelocityRules.parse(VelocityRules.toConfig(rules))).isEqualTo(rules);
        assertThat(VelocityRules.parse(Map.of("rules", List.of()))).isEmpty();
    }

    @Test
    void rejectsInvalidRules() {
        assertThatThrownBy(() -> VelocityRules.parse(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VelocityRules.parse(Map.of("rules", List.of("x"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VelocityRules.parse(rule("EMAIL", "1h", 1, null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VelocityRules.parse(rule("IP", "2h", 1, null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VelocityRules.parse(rule("IP", "1h", null, null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VelocityRules.parse(rule("IP", "1h", 5, 2)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VelocityRules.parse(rule("IP", "1h", 0, null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VelocityRules.parse(rule("IP", "1h", 1.5, null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VelocityRules.parse(Map.of("rules", java.util.Collections.nCopies(21, Map.of()))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static Map<String, Object> rule(String dim, String window, Number challengeAt, Number blockAt) {
        Map<String, Object> r = new HashMap<>();
        r.put("dim", dim);
        r.put("window", window);
        r.put("challengeAt", challengeAt);
        r.put("blockAt", blockAt);
        return Map.of("rules", List.of(r));
    }
}
