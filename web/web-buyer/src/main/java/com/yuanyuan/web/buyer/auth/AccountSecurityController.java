package com.yuanyuan.web.buyer.auth;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.common.web.auth.SessionLogin;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.EmailChangeApi;
import com.yuanyuan.user.api.UserError;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 账号安全：更换登录邮箱（用户“账号安全与找回”；API 与鉴权规范 §会话“敏感操作要求 15 分钟内登录过”；一期收尾 A2，
 * 设计变更 iteration-4 #314、#315）。完成后当前会话换新 id（重新建立会话、旧设备记录吊销），其他设备由用户模块登出。
 * 撤销链接（原邮箱邮件）免登录。
 */
@Tag(name = "buyer-auth")
@RestController
@RequestMapping("/api/buyer/v1/auth/email-change")
class AccountSecurityController {

    private final EmailChangeApi changes;
    private final AuthApi auth;
    private final BuyerAuthController login;
    private final Clock clock;

    AccountSecurityController(EmailChangeApi changes, AuthApi auth, BuyerAuthController login, Clock clock) {
        this.changes = changes;
        this.auth = auth;
        this.login = login;
        this.clock = clock;
    }

    record EmailChangeStartResponse(String changeNo, String challengeId, String maskedEmail, int cooldownSeconds) {}

    record EmailChangeCurrentRequest(String changeNo, String challengeId, String code, String newEmail) {
        @Override
        public String toString() {
            return "EmailChangeCurrentRequest[changeNo=" + changeNo + "]";
        }
    }

    record EmailChangeStepResponse(String changeNo, String challengeId, String maskedEmail) {}

    record EmailChangeNewRequest(String changeNo, String challengeId, String code) {}

    record EmailChangeUndoRequest(String token) {}

    record EmailChangeUndoResponse(boolean reverted) {}

    @Operation(summary = "开始更换邮箱：向当前邮箱发验证码（要求 15 分钟内登录过，否则 401 AUTH_REAUTH_REQUIRED）")
    @BuyerOnly
    @PostMapping("/start")
    EmailChangeStartResponse start(HttpServletRequest http, HttpServletResponse res) {
        SessionPrincipal p = recent(http);
        EmailChangeApi.StartResult r =
                changes.start(p.accountId(), BuyerAuthController.clientIp(http), login.deviceId(http, res));
        return new EmailChangeStartResponse(r.changeNo(), r.challengeId(), r.maskedEmail(), r.cooldownSeconds());
    }

    @Operation(summary = "校验当前邮箱验证码并登记新邮箱，向新邮箱发验证码")
    @BuyerOnly
    @PostMapping("/confirm-current")
    EmailChangeStepResponse confirmCurrent(@RequestBody EmailChangeCurrentRequest req, HttpServletRequest http) {
        SessionPrincipal p = recent(http);
        EmailChangeApi.StepResult r = changes.confirmCurrent(
                p.accountId(),
                req.changeNo(),
                BuyerAuthController.parseId(req.challengeId()),
                req.code(),
                req.newEmail(),
                BuyerAuthController.clientIp(http));
        return new EmailChangeStepResponse(r.changeNo(), r.challengeId(), r.maskedEmail());
    }

    @Operation(summary = "校验新邮箱验证码并完成更换：其他设备登出，当前会话换新 id，新旧邮箱各发一封安全提醒")
    @BuyerOnly
    @PostMapping("/confirm-new")
    BuyerAuthController.BuyerSessionResponse confirmNew(
            @RequestBody EmailChangeNewRequest req, HttpServletRequest http, HttpServletResponse res) {
        SessionPrincipal p = recent(http);
        changes.confirmNew(
                p.accountId(),
                req.changeNo(),
                BuyerAuthController.parseId(req.challengeId()),
                req.code(),
                p.authSessionId());
        // 轮换当前会话：重新建立会话（新 id、新设备登录记录），再吊销旧的设备登录记录
        login.establish(new AuthApi.BuyerLoginResult(p.accountId(), p.displayName(), false), http, res);
        auth.revokeSession(p.accountType(), p.accountId(), p.authSessionId());
        return new BuyerAuthController.BuyerSessionResponse(String.valueOf(p.accountId()), p.displayName(), false);
    }

    @Operation(summary = "撤销邮箱更换（原邮箱邮件中的一次性链接，7 天内有效，免登录）：恢复原邮箱并登出全部设备")
    @PostMapping("/undo")
    EmailChangeUndoResponse undo(@RequestBody EmailChangeUndoRequest req, HttpServletRequest http) {
        boolean ok = changes.revert(req == null ? null : req.token());
        if (ok) {
            SessionLogin.logout(http);
        }
        return new EmailChangeUndoResponse(ok);
    }

    private SessionPrincipal recent(HttpServletRequest http) {
        SessionPrincipal p = Auth.buyer(http);
        if (!p.recentlyAuthenticated(clock.instant())) {
            throw new BizException(UserError.AUTH_REAUTH_REQUIRED);
        }
        return p;
    }
}
