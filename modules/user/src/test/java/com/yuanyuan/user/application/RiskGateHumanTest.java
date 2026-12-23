package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.api.UserError;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 一律要做的人机验证（cn-#98）：站点没启用时不要求；启用时没有令牌或令牌无效都拒绝；通过后风控 CHALLENGE 不再要第二次。 */
class RiskGateHumanTest {

    final RiskApi risk = mock(RiskApi.class);
    final RiskGate gate = new RiskGate(risk);

    @Test
    void notRequiredWhenTheSiteHasNoProvider() {
        when(risk.challengeConfig()).thenReturn(new RiskApi.ChallengeConfig(null, null));
        assertThat(gate.requireHuman(null, "1.1.1.1")).isFalse();
        verify(risk, never()).verifyChallenge(any(), any(), any());
    }

    @Test
    void requiresAValidTokenWhenEnabled() {
        when(risk.challengeConfig()).thenReturn(new RiskApi.ChallengeConfig("ALIYUN_CAPTCHA", "p:s"));
        for (String token : new String[] {null, " ", "bad"}) {
            assertThatThrownBy(() -> gate.requireHuman(token, "1.1.1.1"))
                    .isInstanceOfSatisfying(BizException.class, e -> {
                        assertThat(e.errorCode()).isEqualTo(UserError.RISK_CHALLENGE_REQUIRED);
                        assertThat(e.details()).containsEntry("challengeProvider", "ALIYUN_CAPTCHA");
                    });
        }
        when(risk.verifyChallenge(null, "ok", "1.1.1.1")).thenReturn(true);
        assertThat(gate.requireHuman("ok", "1.1.1.1")).isTrue();
    }

    @Test
    void aVerifiedRequestIsNotChallengedAgainButStillBlocked() {
        RiskApi.RiskAssessRequest request = new RiskApi.RiskAssessRequest(
                "r1", RiskApi.RiskScene.SEND_OTP, "VISITOR", "t", null, null, "1.1.1.1", null, null, Map.of());
        when(risk.assess(request))
                .thenReturn(
                        new RiskApi.RiskAssessment(RiskApi.RiskVerdict.CHALLENGE, List.of(), 50, "ALIYUN_CAPTCHA"),
                        new RiskApi.RiskAssessment(RiskApi.RiskVerdict.BLOCK, List.of(), 100, null));
        gate.require(request, "used", true);
        verify(risk, never()).verifyChallenge(any(), any(), any());
        assertThatThrownBy(() -> gate.require(request, "used", true)).isInstanceOf(BizException.class);
    }
}
