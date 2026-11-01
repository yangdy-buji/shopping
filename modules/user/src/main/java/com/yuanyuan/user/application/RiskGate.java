package com.yuanyuan.user.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.api.RiskApi.RiskAssessment;
import com.yuanyuan.user.api.UserError;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 用户模块自身接入风控（SEND_OTP、SIGN_UP）的处置口径（设计变更 iteration-2 #72）：
 * BLOCK → RISK_BLOCKED（403，通用文案）；CHALLENGE → 迭代 2 未启用人机验证（challengeProvider 为空），
 * 按“稍后再试”拒绝：RISK_CHALLENGE_REQUIRED（429），与迭代 1 的限流体验一致；ALLOW（含降级）放行。
 */
@Component
class RiskGate {

    /** 挑战未启用时建议的重试间隔（与固定窗口的最短粒度相当）。 */
    static final int RETRY_AFTER_SECONDS = 60;

    private final RiskApi risk;

    RiskGate(RiskApi risk) {
        this.risk = risk;
    }

    RiskAssessment require(RiskApi.RiskAssessRequest request) {
        RiskAssessment a = risk.assess(request);
        switch (a.verdict()) {
            case BLOCK -> throw new BizException(UserError.RISK_BLOCKED);
            case CHALLENGE -> {
                if (a.challengeProvider() == null) {
                    throw new BizException(
                            UserError.RISK_CHALLENGE_REQUIRED,
                            UserError.RISK_CHALLENGE_REQUIRED.defaultMessage(),
                            Map.of("retryAfterSeconds", RETRY_AFTER_SECONDS));
                }
                // 人机验证上线后：把 requestId 与 challengeProvider 交给前端完成挑战，再经 verifyChallenge 放行
                throw new BizException(
                        UserError.RISK_CHALLENGE_REQUIRED,
                        UserError.RISK_CHALLENGE_REQUIRED.defaultMessage(),
                        Map.of("challengeProvider", a.challengeProvider(), "riskRequestId", request.requestId()));
            }
            case ALLOW -> {
                // 放行
            }
        }
        return a;
    }
}
