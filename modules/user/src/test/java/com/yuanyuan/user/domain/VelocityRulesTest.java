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

    /** B2B 询盘：同 IP 10 分钟 5 次、24 小时 20 次；同邮箱（ACCOUNT 维度，未登录按邮箱）24 小时 10 次。 */
    @Test
    void b2bInquiryDefaultsUseTheTenMinuteWindow() {
        assertThat(VelocityRules.DEFAULTS.get(RiskScene.B2B_INQUIRY))
                .containsExactly(
                        new Rule("IP", "10m", 5, null),
                        new Rule("IP", "24h", 20, null),
                        new Rule("ACCOUNT", "24h", 10, null));
        Rule ten = VelocityRules.DEFAULTS.get(RiskScene.B2B_INQUIRY).getFirst();
        assertThat(VelocityRules.verdict(ten, 5)).isNull();
        assertThat(VelocityRules.verdict(ten, 6)).isEqualTo(RiskVerdict.CHALLENGE);
        assertThat(VelocityRules.bucket(ten, 600_000L * 3 + 599_999)).isEqualTo(3);
        assertThat(VelocityRules.secondsLeft(ten, 600_000L * 3 + 1_000)).isEqualTo(599);
        assertThat(VelocityRules.parse(VelocityRules.toConfig(VelocityRules.DEFAULTS.get(RiskScene.B2B_INQUIRY))))
                .isEqualTo(VelocityRules.DEFAULTS.get(RiskScene.B2B_INQUIRY));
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

    /** UAT E22：固定窗口剩余秒数（向上取整、至少 1）。 */
    @Test
    void secondsLeftInWindow() {
        VelocityRules.Rule hour = new VelocityRules.Rule("IP", "1h", 20, null);
        VelocityRules.Rule minute = new VelocityRules.Rule("IP", "1m", 5, null);
        assertThat(VelocityRules.secondsLeft(hour, 3_600_000L * 5)).isEqualTo(3600);
        assertThat(VelocityRules.secondsLeft(hour, 3_600_000L * 5 + 1_000)).isEqualTo(3599);
        assertThat(VelocityRules.secondsLeft(hour, 3_600_000L * 5 + 1_500)).isEqualTo(3599);
        assertThat(VelocityRules.secondsLeft(hour, 3_600_000L * 6 - 1)).isEqualTo(1);
        assertThat(VelocityRules.secondsLeft(minute, 60_000L * 7 + 59_000)).isEqualTo(1);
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
