package com.yuanyuan.web.buyer.account;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.common.web.auth.SessionLogin;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.PrivacyRequestApi;
import com.yuanyuan.user.api.PrivacyRequestType;
import com.yuanyuan.user.api.UserError;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 账户注销（买家端 #19；隐私与合规“注销流程”；一期收尾 A2，设计变更 iteration-4 #316、#317）：注销即一条已验证的 DELETE 隐私请求，
 * 复用 A1 的删除执行器（先发 ACCOUNT_CLOSED 确认，再去标识化）。要求 15 分钟内登录过；有未完结订单或售后时拒绝（ClosureGuard）。
 * 提交后当前会话立即登出，其他设备由删除执行器登出。
 */
@Tag(name = "buyer-account")
@RestController
@RequestMapping("/api/buyer/v1/account")
@BuyerOnly
class AccountClosureController {

    private final PrivacyRequestApi requests;
    private final ClosureGuard guard;
    private final Clock clock;

    AccountClosureController(PrivacyRequestApi requests, ClosureGuard guard, Clock clock) {
        this.requests = requests;
        this.guard = guard;
        this.clock = clock;
    }

    /**
     * @param canClose 没有阻止原因
     * @param blockers OPEN_ORDERS（未完结订单）/ OPEN_RETURNS（进行中的售后）
     * @param reauthRequired 需要先重新登录（超过 15 分钟）
     */
    record ClosureCheckResponse(boolean canClose, List<String> blockers, boolean reauthRequired) {}

    /** @param confirm 必须为 true（页面二次确认） */
    record CloseAccountRequest(String requestId, Boolean confirm, String jurisdiction) {}

    record CloseAccountResponse(String requestNo, String status, Instant dueAt) {}

    @Operation(summary = "注销前检查：未完结订单 / 售后、是否需要重新登录")
    @GetMapping("/closure-check")
    ResponseEntity<ClosureCheckResponse> check(HttpServletRequest http) {
        SessionPrincipal p = Auth.buyer(http);
        List<String> blockers = guard.blockers(p.accountId());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new ClosureCheckResponse(
                        blockers.isEmpty(), blockers, !p.recentlyAuthenticated(clock.instant())));
    }

    @Operation(summary = "注销账户：提交已验证的删除请求并登出（15 分钟内登录过；有未完结订单或售后 422 USER_CLOSURE_BLOCKED）；幂等键 requestId")
    @PostMapping("/close")
    CloseAccountResponse close(
            @RequestBody CloseAccountRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.buyer(http);
        if (req == null || !Boolean.TRUE.equals(req.confirm())) {
            throw new BizException(UserError.PRIVACY_INPUT_INVALID);
        }
        guard.requireCloseable(p, clock.instant());
        String requestId = req.requestId() != null && !req.requestId().isBlank() ? req.requestId() : idempotencyKey;
        PrivacyRequestApi.SubmitResult r = requests.submit(new PrivacyRequestApi.SubmitPrivacyRequestCommand(
                requestId,
                PrivacyRequestType.DELETE,
                p.accountId(),
                null,
                req.jurisdiction(),
                false,
                http.getRemoteAddr(),
                http.getHeader("User-Agent")));
        SessionLogin.logout(http);
        return new CloseAccountResponse(r.requestNo(), r.status().name(), r.dueAt());
    }
}
