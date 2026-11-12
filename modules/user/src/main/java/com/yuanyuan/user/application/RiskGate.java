package com.yuanyuan.user.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.api.RiskApi.RiskAssessment;
import com.yuanyuan.user.api.UserError;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 用户模块自身接入风控（SEND_OTP、SIGN_UP）的处置口径（设计变更 iteration-2 #72、iteration-4 #300）：
 * BLOCK → RISK_BLOCKED（403，通用文案）；CHALLENGE → 人机验证未启用（challengeProvider 为空）时按“稍后再试”拒绝：
 * RISK_CHALLENGE_REQUIRED（429 + Retry-After）；启用时带令牌且 {@link RiskApi#verifyChallenge} 通过则放行，
 * 否则 RISK_CHALLENGE_REQUIRED 带 challengeProvider，前端完成挑战后带令牌重试；ALLOW（含降级）放行。
 */
@Component
class RiskGate {

    /** 挑战未启用、且判定没有给出窗口剩余秒数（重放已落库的判定、信号类 CHALLENGE）时的重试间隔（与固定窗口的最短粒度相当）。 */
    static final int RETRY_AFTER_SECONDS = 60;

    private final RiskApi risk;

    RiskGate(RiskApi risk) {
        this.risk = risk;
    }

    /** “请 N 分钟后再试”：不到 1 分钟按 1 分钟，2 小时及以上按小时（向上取整）。 */
    static MessageText waitText(int seconds) {
        int minutes = (seconds + 59) / 60;
        if (minutes <= 1) {
            return MessageText.variant(UserError.RISK_CHALLENGE_REQUIRED, "retryInAMinute");
        }
        if (minutes < 120) {
            return MessageText.variant(UserError.RISK_CHALLENGE_REQUIRED, "retryInMinutes", minutes);
        }
        return MessageText.variant(UserError.RISK_CHALLENGE_REQUIRED, "retryInHours", (minutes + 59) / 60);
    }

    RiskAssessment require(RiskApi.RiskAssessRequest request) {
        return require(request, null);
    }

    RiskAssessment require(RiskApi.RiskAssessRequest request, String challengeToken) {
        RiskAssessment a = risk.assess(request);
        switch (a.verdict()) {
            case BLOCK -> throw new BizException(UserError.RISK_BLOCKED);
            case CHALLENGE -> {
                if (a.challengeProvider() == null) {
                    // 按触发的限频窗口剩余秒数告诉买家真实等待时间（UAT E22，变更 iteration-5 #754）
                    Integer left = a.retryAfterSeconds();
                    int retryAfter = left == null || left <= 0 ? RETRY_AFTER_SECONDS : left;
                    throw new BizException(
                            UserError.RISK_CHALLENGE_REQUIRED,
                            left == null ? MessageText.of(UserError.RISK_CHALLENGE_REQUIRED) : waitText(retryAfter),
                            Map.of("retryAfterSeconds", retryAfter));
                }
                if (challengeToken != null
                        && !challengeToken.isBlank()
                        && risk.verifyChallenge(request.requestId(), challengeToken, request.ip())) {
                    return a;
                }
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
