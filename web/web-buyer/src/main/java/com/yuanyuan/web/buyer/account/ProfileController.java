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
 * 头像（cn-#160）先经 {@link AvatarUploadController} 直传，再把 key 作为 avatarUrl 保存；手机号不在设计的资料命令里。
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
    /** phoneMasked：掩码后的手机号（如 138****1234），没有为 null（小程序个人信息页，cn-#56）。avatarUrl：头像公开地址，没有为空串（cn-#160）。 */
    record ProfileResponse(String userId, String email, String nickname, String phoneMasked, String avatarUrl) {}

    /**
     * 不用 record：要区分“没传 avatarUrl”（头像不变，兼容只改昵称的旧客户端）与“传 null 或空串”（清空头像）。
     * 没传时 setter 不会被调用，字段保持 null；传 null 时 setter 记为空串。
     */
    static final class ProfileUpdateRequest {
        private String nickname;
        private String avatarUrl;

        public String getNickname() {
            return nickname;
        }

        public void setNickname(String nickname) {
            this.nickname = nickname;
        }

        public String getAvatarUrl() {
            return avatarUrl;
        }

        public void setAvatarUrl(String avatarUrl) {
            this.avatarUrl = avatarUrl == null ? "" : avatarUrl;
        }
    }

    @Operation(summary = "我的资料")
    @GetMapping
    ProfileResponse get(HttpServletRequest http) {
        return response(buyers.getBuyer(Auth.buyer(http).accountId()));
    }

    @Operation(
            summary =
                    "修改资料（昵称 1–50 字符，去首尾空白；avatarUrl 传头像上传得到的 key，不传不变，空串或 null 清空，只改头像可不传昵称；与当前值相同不写库）；不合规 400 USER_PROFILE_INVALID")
    @PutMapping
    ProfileResponse update(@RequestBody ProfileUpdateRequest req, HttpServletRequest http) {
        SessionPrincipal p = Auth.buyer(http);
        BuyerApi.BuyerView v = buyers.updateProfile(
                p.accountId(),
                new BuyerApi.UpdateProfileCommand(
                        req == null ? null : req.getNickname(), req == null ? null : req.getAvatarUrl()));
        if (v.nickname() != null && !v.nickname().equals(p.displayName())) {
            SessionLogin.bind(http, p.withDisplayName(v.nickname()));
        }
        return response(v);
    }

    private static ProfileResponse response(BuyerApi.BuyerView v) {
        return new ProfileResponse(
                String.valueOf(v.userId()),
                v.email(),
                v.nickname(),
                v.phoneMasked(),
                v.avatarUrl() == null ? "" : v.avatarUrl());
    }
}
