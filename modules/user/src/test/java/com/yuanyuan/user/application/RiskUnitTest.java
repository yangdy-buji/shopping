package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.api.RiskApi.RiskAssessment;
import com.yuanyuan.user.api.RiskApi.RiskScene;
import com.yuanyuan.user.api.RiskApi.RiskVerdict;
import com.yuanyuan.user.domain.VelocityRules;
import com.yuanyuan.user.infrastructure.RiskConfigMapper;
import com.yuanyuan.user.infrastructure.RiskConfigRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 风控的阈值读取 / 校验与调用方处置口径（不依赖容器）。 */
class RiskUnitTest {

    private final JsonMapper json = JsonMapper.builder().build();

    private static RiskConfigRow row(String key, String value) {
        RiskConfigRow r = new RiskConfigRow();
        r.configKey = key;
        r.configValue = value;
        r.updatedBy = 1L;
        return r;
    }

    @Test
    void configStoreFallsBackToDefaultsAndCachesRows() {
        RiskConfigMapper mapper = mock(RiskConfigMapper.class);
        when(mapper.selectList(any()))
                .thenReturn(List.of(
                        row("velocity.SIGN_UP", "{\"rules\":[{\"dim\":\"IP\",\"window\":\"1m\",\"blockAt\":2}]}"),
                        row("velocity.SEND_OTP", "not json"),
                        row("assess.timeout-ms", "{\"value\":40}")));
        RiskConfigStore store =
                new RiskConfigStore(mapper, json, Clock.fixed(Instant.parse("2026-11-20T00:00:00Z"), ZoneOffset.UTC));
        assertThat(store.rules(RiskScene.SIGN_UP)).containsExactly(new VelocityRules.Rule("IP", "1m", null, 2));
        assertThat(store.rules(RiskScene.SEND_OTP)).isEqualTo(VelocityRules.DEFAULTS.get(RiskScene.SEND_OTP));
        assertThat(store.rules(RiskScene.REDEEM_CODE)).isEmpty();
        assertThat(store.timeout()).isEqualTo(Duration.ofMillis(40));
        verify(mapper, times(1)).selectList(any());
        store.invalidate();
        store.rows();
        verify(mapper, times(2)).selectList(any());
    }

    @Test
    void timeoutDefaultsWhenDatabaseFails() {
        RiskConfigMapper mapper = mock(RiskConfigMapper.class);
        when(mapper.selectList(any())).thenThrow(new IllegalStateException("db down"));
        RiskConfigStore store = new RiskConfigStore(mapper, json, Clock.systemUTC());
        assertThat(store.timeout()).isEqualTo(Duration.ofMillis(RiskConfigStore.DEFAULT_TIMEOUT_MS));
    }

    @Test
    void validatesConfigWrites() {
        assertThat(RiskConfigStore.validate("assess.timeout-ms", Map.of("value", 200)))
                .isEqualTo(Map.of("value", 200));
        assertThat(RiskConfigStore.keys()).contains("velocity.SEND_OTP", "velocity.REDEEM_CODE", "assess.timeout-ms");
        assertThat(RiskConfigStore.defaultValue("assess.timeout-ms")).isEqualTo(Map.of("value", 150));
        assertThat(RiskConfigStore.defaultValue("velocity.SIGN_UP")).containsKey("rules");
        assertThatThrownBy(() -> RiskConfigStore.validate("unknown", Map.of()))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", "RISK_CONFIG_INVALID");
        assertThatThrownBy(() -> RiskConfigStore.validate("assess.timeout-ms", Map.of("value", 5)))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> RiskConfigStore.validate("velocity.SEND_OTP", Map.of("rules", "x")))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> RiskConfigStore.validate(null, Map.of())).isInstanceOf(BizException.class);
    }

    @Test
    void gateMapsVerdictsToIteration2Handling() {
        RiskApi api = mock(RiskApi.class);
        RiskGate gate = new RiskGate(api);
        RiskApi.RiskAssessRequest req = new RiskApi.RiskAssessRequest(
                "r1", RiskScene.SEND_OTP, "VISITOR", "x", null, null, null, null, null, Map.of());

        when(api.assess(req)).thenReturn(new RiskAssessment(RiskVerdict.ALLOW, List.of(), 0, null));
        assertThat(gate.require(req).verdict()).isEqualTo(RiskVerdict.ALLOW);

        when(api.assess(req)).thenReturn(new RiskAssessment(RiskVerdict.BLOCK, List.of("BLOCKLIST_IP"), 100, null));
        assertThatThrownBy(() -> gate.require(req)).hasFieldOrPropertyWithValue("code", "RISK_BLOCKED");

        when(api.assess(req)).thenReturn(new RiskAssessment(RiskVerdict.CHALLENGE, List.of("VELOCITY_IP"), 60, null));
        assertThatThrownBy(() -> gate.require(req)).isInstanceOfSatisfying(BizException.class, e -> {
            assertThat(e.code()).isEqualTo("RISK_CHALLENGE_REQUIRED");
            assertThat(e.details()).containsEntry("retryAfterSeconds", RiskGate.RETRY_AFTER_SECONDS);
        });

        when(api.assess(req))
                .thenReturn(new RiskAssessment(RiskVerdict.CHALLENGE, List.of("VELOCITY_IP"), 60, "TURNSTILE"));
        assertThatThrownBy(() -> gate.require(req))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.details()).containsEntry("challengeProvider", "TURNSTILE"));

        // 人机验证启用（变更 iteration-4 #300）：带令牌且校验通过放行，校验失败仍要求挑战；BLOCK 不受令牌影响
        when(api.verifyChallenge("r1", "good", null)).thenReturn(true);
        when(api.verifyChallenge("r1", "bad", null)).thenReturn(false);
        assertThat(gate.require(req, "good").verdict()).isEqualTo(RiskVerdict.CHALLENGE);
        assertThatThrownBy(() -> gate.require(req, "bad"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.details()).containsEntry("riskRequestId", "r1"));
        when(api.assess(req)).thenReturn(new RiskAssessment(RiskVerdict.BLOCK, List.of("BLOCKLIST_IP"), 100, null));
        assertThatThrownBy(() -> gate.require(req, "good")).hasFieldOrPropertyWithValue("code", "RISK_BLOCKED");
    }

    /** UAT E22：按窗口剩余秒数给出 retryAfterSeconds 与文案；没有剩余秒数（重放判定、信号类）沿用 60 秒与“稍后再试”。 */
    @Test
    void retryAfterUsesWindowRemainder() {
        RiskApi api = mock(RiskApi.class);
        RiskGate gate = new RiskGate(api);
        RiskApi.RiskAssessRequest req = new RiskApi.RiskAssessRequest(
                "r3", RiskScene.SIGN_UP, "VISITOR", "x", null, null, null, null, null, Map.of());
        when(api.assess(req))
                .thenReturn(new RiskAssessment(RiskVerdict.CHALLENGE, List.of("VELOCITY_IP"), 60, null, 2_501));
        assertThatThrownBy(() -> gate.require(req)).isInstanceOfSatisfying(BizException.class, e -> {
            assertThat(e.details()).containsEntry("retryAfterSeconds", 2_501);
            assertThat(e.getMessage()).isEqualTo("Too many attempts. Please try again in 42 minutes.");
        });
        when(api.assess(req))
                .thenReturn(new RiskAssessment(RiskVerdict.CHALLENGE, List.of("VELOCITY_IP"), 60, null, 0));
        assertThatThrownBy(() -> gate.require(req))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.details()).containsEntry("retryAfterSeconds", RiskGate.RETRY_AFTER_SECONDS));
        when(api.assess(req))
                .thenReturn(new RiskAssessment(RiskVerdict.CHALLENGE, List.of("VELOCITY_IP"), 60, null, null));
        assertThatThrownBy(() -> gate.require(req))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.getMessage()).isEqualTo("Too many attempts. Please try again later."));
        assertThat(RiskGate.waitText(30).key()).isEqualTo("RISK_CHALLENGE_REQUIRED.retryInAMinute");
        assertThat(RiskGate.waitText(60).key()).isEqualTo("RISK_CHALLENGE_REQUIRED.retryInAMinute");
        assertThat(RiskGate.waitText(61).args()).containsExactly("2");
        assertThat(RiskGate.waitText(119 * 60).args()).containsExactly("119");
        assertThat(RiskGate.waitText(23 * 3600 + 1).key()).isEqualTo("RISK_CHALLENGE_REQUIRED.retryInHours");
        assertThat(RiskGate.waitText(23 * 3600 + 1).args()).containsExactly("24");
    }

    @Test
    void challengeWithoutProviderIgnoresTokens() {
        RiskApi api = mock(RiskApi.class);
        RiskGate gate = new RiskGate(api);
        RiskApi.RiskAssessRequest req = new RiskApi.RiskAssessRequest(
                "r2", RiskScene.SEND_OTP, "VISITOR", "x", null, null, null, null, null, Map.of());
        when(api.assess(req)).thenReturn(new RiskAssessment(RiskVerdict.CHALLENGE, List.of("VELOCITY_IP"), 60, null));
        when(api.verifyChallenge("r2", "good", null)).thenReturn(true);
        assertThatThrownBy(() -> gate.require(req, "good"))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.details()).containsEntry("retryAfterSeconds", RiskGate.RETRY_AFTER_SECONDS));
    }
}
