package com.yuanyuan.web.seller;

import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.common.web.auth.SessionLogin;
import com.yuanyuan.common.web.auth.StaffOnly;
import com.yuanyuan.merchant.api.SellerAccountApi;
import com.yuanyuan.merchant.api.SellerAccountApi.StaffSession;
import com.yuanyuan.merchant.api.SellerRole;
import com.yuanyuan.user.api.AuthApi.SendOtpResult;
import com.yuanyuan.user.api.LoginCodeApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 商家员工登录（邮箱验证码，变更 iteration-5 #1065）。 */
@Tag(name = "seller-auth")
@RestController
@RequestMapping("/api/seller/v1/auth")
class SellerAuthController {

    private static final Logger log = LoggerFactory.getLogger(SellerAuthController.class);

    private final LoginCodeApi codes;
    private final SellerAccountApi accounts;
    private final SellerSessions sessions;

    SellerAuthController(LoginCodeApi codes, SellerAccountApi accounts, SellerSessions sessions) {
        this.codes = codes;
        this.accounts = accounts;
        this.sessions = sessions;
    }

    record SellerCodeRequest(String email, String challengeToken) {
        @Override
        public String toString() {
            return "SellerCodeRequest[]";
        }
    }

    record SellerCodeResponse(String challengeId, int cooldownSeconds) {}

    record SellerLoginRequest(String challengeId, String email, String code) {
        @Override
        public String toString() {
            return "SellerLoginRequest[]";
        }
    }

    /**
     * @param sellerStatus ONBOARDING（只能填资料）/ ACTIVE / SUSPENDED（不能动商品）
     * @param permissions 当前可用的权限点，前端据此显示菜单
     * @param siteCountry 站点国家（US / CN）：网页按它决定单位、地区与币种
     * @param siteBusinessZone 站点业务日时区：网页上的时间都按它显示
     */
    record SellerSessionJson(
            String staffId,
            String name,
            SellerRole role,
            String sellerId,
            String sellerName,
            String sellerStatus,
            List<String> permissions,
            String siteCountry,
            String siteBusinessZone) {}

    @Operation(operationId = "sellerSendCode", summary = "发登录验证码（邮箱有没有账号，返回都一样；没有账号的不发邮件）")
    @PublicEndpoint
    @PostMapping("/code")
    SellerCodeResponse code(@RequestBody SellerCodeRequest req, HttpServletRequest http) {
        SendOtpResult r = codes.sendSellerCode(
                req.email(), http.getRemoteAddr(), req.challengeToken(), accounts.canSignIn(req.email()));
        return new SellerCodeResponse(String.valueOf(r.challengeId()), r.cooldownSeconds());
    }

    @Operation(operationId = "sellerLogin", summary = "验证码登录")
    @PublicEndpoint
    @PostMapping("/login")
    SellerSessionJson login(@RequestBody SellerLoginRequest req, HttpServletRequest http) {
        String email = codes.verifySellerCode(SellerArguments.id(req.challengeId()), req.email(), req.code());
        StaffSession s = accounts.login(email);
        sessions.signIn(http, s);
        log.info("seller staff signed in: staffId={}, sellerId={}", s.staffId(), s.sellerId());
        return json(s);
    }

    @Operation(operationId = "sellerSession", summary = "当前登录的员工与商家")
    @StaffOnly
    @GetMapping("/session")
    SellerSessionJson session(HttpServletRequest http) {
        return json(SellerSessions.current(http));
    }

    @Operation(operationId = "sellerLogout", summary = "退出登录")
    @PublicEndpoint
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(HttpServletRequest http) {
        SessionLogin.logout(http);
    }

    private static SellerSessionJson json(StaffSession s) {
        return new SellerSessionJson(
                String.valueOf(s.staffId()),
                s.name(),
                s.role(),
                String.valueOf(s.sellerId()),
                s.sellerName(),
                s.sellerStatus(),
                s.permissions().stream().sorted().toList(),
                SiteContext.country(),
                SiteContext.businessZone().getId());
    }
}
