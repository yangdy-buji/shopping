package com.yuanyuan.web.buyer.account;

import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.user.api.BuyerApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 头像直传签发（cn-#160）：上传后把 key 交给 PUT /account/profile 的 avatarUrl 才生效。 */
@Tag(name = "buyer-account")
@RestController
@RequestMapping("/api/buyer/v1/account/avatar-uploads")
@BuyerOnly
class AvatarUploadController {

    private final BuyerApi buyers;

    AvatarUploadController(BuyerApi buyers) {
        this.buyers = buyers;
    }

    record AvatarUploadRequest(String contentType, Long contentLength) {}

    record AvatarUploadResponse(String key, String uploadUrl, Instant expiresAt, Map<String, String> headers) {}

    @Operation(
            summary =
                    "头像上传：签发预签名 PUT（JPEG / PNG / WebP，≤ 2MB，15 分钟有效）；上传后把 key 作为 avatarUrl 提交 PUT /account/profile；类型不支持 415 USER_AVATAR_TYPE_UNSUPPORTED，超限 413 USER_AVATAR_TOO_LARGE")
    @PostMapping
    AvatarUploadResponse createAvatarUpload(@RequestBody AvatarUploadRequest req, HttpServletRequest http) {
        BuyerApi.AvatarUpload u = buyers.createAvatarUpload(
                Auth.buyer(http).accountId(), req.contentType(), req.contentLength() == null ? 0 : req.contentLength());
        return new AvatarUploadResponse(u.key(), u.uploadUrl(), u.expiresAt(), u.headers());
    }
}
