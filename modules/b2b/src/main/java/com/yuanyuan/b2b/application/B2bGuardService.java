package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.B2bGuardApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.api.RiskApi.RiskAssessRequest;
import com.yuanyuan.user.api.RiskApi.RiskAssessment;
import com.yuanyuan.user.api.RiskApi.RiskScene;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** 防刷：经 user 的风控（它再经 channel-open 验 Turnstile）。 */
@Service
class B2bGuardService implements B2bGuardApi {

    private static final String ACTOR = "B2B_VISITOR";

    private final RiskApi risk;

    B2bGuardService(RiskApi risk) {
        this.risk = risk;
    }

    @Override
    public void requireHuman(String turnstileToken, String ip) {
        if (risk.challengeConfig().provider() == null) {
            return;
        }
        if (turnstileToken == null
                || turnstileToken.isBlank()
                || !risk.verifyChallenge(null, turnstileToken.strip(), ip)) {
            throw new BizException(B2bError.B2B_HUMAN_CHECK_FAILED);
        }
    }

    @Override
    public String siteKey() {
        return risk.challengeConfig().siteKey();
    }

    @Override
    public Verdict assess(RiskScene scene, String email, String ip) {
        RiskAssessment a = risk.assess(new RiskAssessRequest(
                "b2b-" + UUID.randomUUID(), scene, ACTOR, null, email, null, ip, null, null, Map.of()));
        return switch (a.verdict()) {
            case ALLOW -> Verdict.ALLOW;
            case BLOCK -> throw new BizException(B2bError.B2B_SUBMIT_BLOCKED);
            case CHALLENGE -> {
                if (risk.challengeConfig().provider() == null) {
                    // 没有人机验证可过：按风控的约定当“稍后再试”，不放行
                    throw new BizException(
                            CommonError.COMMON_RATE_LIMITED,
                            CommonError.COMMON_RATE_LIMITED.defaultMessage(),
                            a.retryAfterSeconds() == null
                                    ? Map.of()
                                    : Map.of("retryAfterSeconds", a.retryAfterSeconds()));
                }
                yield Verdict.CHALLENGE;
            }
        };
    }
}
