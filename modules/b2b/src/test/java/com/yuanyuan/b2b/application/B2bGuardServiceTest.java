package com.yuanyuan.b2b.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.B2bGuardApi.Verdict;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.api.RiskApi.ChallengeConfig;
import com.yuanyuan.user.api.RiskApi.RiskAssessment;
import com.yuanyuan.user.api.RiskApi.RiskScene;
import com.yuanyuan.user.api.RiskApi.RiskVerdict;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class B2bGuardServiceTest {

    final RiskApi risk = mock(RiskApi.class);
    final B2bGuardService guard = new B2bGuardService(risk);

    void turnstile(boolean on) {
        when(risk.challengeConfig())
                .thenReturn(on ? new ChallengeConfig("TURNSTILE", "site-key") : new ChallengeConfig(null, null));
    }

    void verdict(RiskVerdict v, Integer retryAfter) {
        when(risk.assess(any())).thenReturn(new RiskAssessment(v, List.of(), 0, null, retryAfter));
    }

    @Test
    void withoutTurnstileNobodyIsAsked() {
        turnstile(false);
        assertThatCode(() -> guard.requireHuman(null, "203.0.113.1")).doesNotThrowAnyException();
        verify(risk, never()).verifyChallenge(any(), any(), any());
        assertThat(guard.siteKey()).isNull();
    }

    @Test
    void withTurnstileMissingOrRejectedTokensFail() {
        turnstile(true);
        for (String token : new String[] {null, " ", "bad"}) {
            assertThatThrownBy(() -> guard.requireHuman(token, "203.0.113.1"))
                    .isInstanceOfSatisfying(
                            BizException.class,
                            e -> assertThat(e.errorCode()).isEqualTo(B2bError.B2B_HUMAN_CHECK_FAILED));
        }
        // 空令牌不用问渠道
        verify(risk, times(1)).verifyChallenge(any(), any(), any());
        when(risk.verifyChallenge(isNull(), org.mockito.ArgumentMatchers.eq("good"), any()))
                .thenReturn(true);
        assertThatCode(() -> guard.requireHuman("good", "203.0.113.1")).doesNotThrowAnyException();
        assertThat(guard.siteKey()).isEqualTo("site-key");
    }

    @Test
    void blockIsRefused() {
        turnstile(true);
        verdict(RiskVerdict.BLOCK, null);
        assertThatThrownBy(() -> guard.assess(RiskScene.B2B_INQUIRY, "a@acme.com", "203.0.113.1"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.errorCode()).isEqualTo(B2bError.B2B_SUBMIT_BLOCKED));
    }

    @Test
    void challengeMeansTurnstileAgainOrTryLater() {
        verdict(RiskVerdict.CHALLENGE, 42);
        turnstile(true);
        assertThat(guard.assess(RiskScene.B2B_INQUIRY, "a@acme.com", "203.0.113.1"))
                .isEqualTo(Verdict.CHALLENGE);
        turnstile(false);
        assertThatThrownBy(() -> guard.assess(RiskScene.B2B_INQUIRY, "a@acme.com", "203.0.113.1"))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.errorCode()).isEqualTo(CommonError.COMMON_RATE_LIMITED);
                    assertThat(e.details()).containsEntry("retryAfterSeconds", 42);
                });
    }

    @Test
    void everyAttemptIsCountedOnItsOwn() {
        turnstile(false);
        verdict(RiskVerdict.ALLOW, null);
        assertThat(guard.assess(RiskScene.B2B_INQUIRY, "a@acme.com", "203.0.113.1"))
                .isEqualTo(Verdict.ALLOW);
        guard.assess(RiskScene.B2B_INQUIRY, "a@acme.com", "203.0.113.1");
        ArgumentCaptor<RiskApi.RiskAssessRequest> c = ArgumentCaptor.forClass(RiskApi.RiskAssessRequest.class);
        verify(risk, times(2)).assess(c.capture());
        Set<String> ids = new HashSet<>();
        c.getAllValues().forEach(r -> ids.add(r.requestId()));
        assertThat(ids).hasSize(2).allMatch(i -> i.length() <= 64);
        assertThat(c.getValue().actorId()).isNull();
        assertThat(c.getValue().email()).isEqualTo("a@acme.com");
    }
}
