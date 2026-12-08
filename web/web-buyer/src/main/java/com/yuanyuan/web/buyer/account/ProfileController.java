package com.yuanyuan.web.buyer.account;

import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.common.web.auth.SessionLogin;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.BuyerApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 账户资料（买家端 #19“资料”；设计 BuyerApi.updateProfile，变更 iteration-5 #705）：查看与修改显示名（昵称）。
 * 昵称规则在用户模块（BuyerProfileRules）；修改后当前会话的显示名随之更新，其他设备在下一次会话复核时更新。
 * 一期没有买家头像上传，不收 avatarUrl；手机号不在设计的资料命令里。
 */
@Tag(name = "buyer-account")
@RestController
@RequestMapping("/api/buyer/v1/account/profile")
@BuyerOnly
class ProfileController {

    private final BuyerApi buyers;

    ProfileController(BuyerApi buyers) {
        this.buyers = buyers;
    }

    /** @param nickname 显示名，为空时页面按邮箱前缀显示 */
    /** phoneMasked：掩码后的手机号（如 138****1234），没有为 null（小程序个人信息页，cn-#56）。 */
    record ProfileResponse(String userId, String email, String nickname, String phoneMasked) {}

    record ProfileUpdateRequest(String nickname) {}

    @Operation(summary = "我的资料")
    @GetMapping
    ProfileResponse get(HttpServletRequest http) {
        return response(buyers.getBuyer(Auth.buyer(http).accountId()));
    }

    @Operation(summary = "修改资料（昵称 1–50 字符，去首尾空白；与当前值相同不写库）；不合规 400 USER_PROFILE_INVALID")
    @PutMapping
    ProfileResponse update(@RequestBody ProfileUpdateRequest req, HttpServletRequest http) {
        SessionPrincipal p = Auth.buyer(http);
        BuyerApi.BuyerView v = buyers.updateProfile(
                p.accountId(), new BuyerApi.UpdateProfileCommand(req == null ? null : req.nickname(), null));
        if (v.nickname() != null && !v.nickname().equals(p.displayName())) {
            SessionLogin.bind(http, p.withDisplayName(v.nickname()));
        }
        return response(v);
    }

    private static ProfileResponse response(BuyerApi.BuyerView v) {
        return new ProfileResponse(String.valueOf(v.userId()), v.email(), v.nickname(), v.phoneMasked());
    }
}
