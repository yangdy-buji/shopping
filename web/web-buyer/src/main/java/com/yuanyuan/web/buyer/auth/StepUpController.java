package com.yuanyuan.web.buyer.auth;

import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.user.api.StepUpApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 查看数字凭证前的二次验证（专题“虚拟商品与租赁”“安全发放”；迭代 5 切片 5A，变更 iteration-5 #11）：向账号邮箱发 6 位验证码，
 * 校验后返回 10 分钟有效的验证令牌，买家端随 POST /credentials/{deliveryNo}/view 提交。
 */
@Tag(name = "buyer-auth")
@RestController
@RequestMapping("/api/buyer/v1/auth/step-up")
@BuyerOnly
class StepUpController {

    private final StepUpApi stepUp;
    private final BuyerAuthController login;

    StepUpController(StepUpApi stepUp, BuyerAuthController login) {
        this.stepUp = stepUp;
        this.login = login;
    }

    record StepUpStartResponse(String challengeId, String maskedEmail, int cooldownSeconds) {}

    record StepUpVerifyRequest(String challengeId, String code) {
        @Override
        public String toString() {
            return "StepUpVerifyRequest[challengeId=" + challengeId + "]";
        }
    }

    record StepUpVerifyResponse(String verificationToken, Instant expiresAt) {
        @Override
        public String toString() {
            return "StepUpVerifyResponse[expiresAt=" + expiresAt + "]";
        }
    }

    @Operation(summary = "开始二次验证（查看凭证）：向账号邮箱发验证码")
    @PostMapping("/start")
    StepUpStartResponse start(HttpServletRequest http, HttpServletResponse res) {
        StepUpApi.StartView v = stepUp.start(
                Auth.buyer(http).accountId(), BuyerAuthController.clientIp(http), login.deviceId(http, res));
        return new StepUpStartResponse(v.challengeId(), v.maskedEmail(), v.cooldownSeconds());
    }

    @Operation(summary = "校验验证码，返回 10 分钟有效的验证令牌")
    @PostMapping("/verify")
    StepUpVerifyResponse verify(
            @RequestBody StepUpVerifyRequest req, HttpServletRequest http, HttpServletResponse res) {
        StepUpApi.TokenView t =
                stepUp.verify(Auth.buyer(http).accountId(), BuyerAuthController.parseId(req.challengeId()), req.code());
        res.setHeader("Cache-Control", "no-store");
        return new StepUpVerifyResponse(t.token(), t.expiresAt());
    }
}
