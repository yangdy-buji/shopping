package com.yuanyuan.web.open.listing;

import com.yuanyuan.product.api.ListingProtocolApi;
import com.yuanyuan.product.api.ListingProtocolApi.ClientType;
import com.yuanyuan.product.api.ListingProtocolApi.ImageUploadTicket;
import com.yuanyuan.product.api.ListingProtocolApi.ListingCaller;
import com.yuanyuan.user.api.OpenApiKeyApi.ApiKeyPrincipal;
import com.yuanyuan.web.open.auth.ApiKeyInterceptor;
import com.yuanyuan.web.open.auth.OpenAccess;
import com.yuanyuan.web.open.auth.OpenRateLimiter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 发品协议图片上传（设计“公网访问与发布 / 安全”的 uploadImage；变更 iteration-4 #384）：签发预签名 PUT，Agent 直传对象存储，
 * 随后在文档 images[].uploadId 引用。需 listing:write；与校验共用限频档位。
 */
@Tag(name = "open-listing")
@RestController
@RequestMapping("/open/listing/v1")
class ListingUploadController {

    private final ListingProtocolApi protocol;
    private final OpenRateLimiter limiter;

    ListingUploadController(ListingProtocolApi protocol, OpenRateLimiter limiter) {
        this.protocol = protocol;
        this.limiter = limiter;
    }

    /** @param contentType image/jpeg、image/png 或 image/webp；contentLength 字节数（≤ 10 MB） */
    record UploadRequest(String contentType, Long contentLength) {}

    /** PUT uploadUrl 时必须带 headers 中的请求头（Content-Type、Content-Length），否则签名不匹配。 */
    record UploadTicketView(
            String uploadId, String uploadUrl, String method, Map<String, String> headers, Instant expiresAt) {
        static UploadTicketView of(ImageUploadTicket t) {
            return new UploadTicketView(
                    t.uploadId(),
                    t.uploadUrl(),
                    "PUT",
                    Map.of("Content-Type", t.contentType(), "Content-Length", String.valueOf(t.contentLength())),
                    t.expiresAt());
        }
    }

    @Operation(summary = "签发图片上传（预签名 PUT，15 分钟内有效；JPEG / PNG / WebP ≤ 10 MB）")
    @OpenAccess(scopes = ListingProtocolApi.SCOPE_WRITE)
    @PostMapping(value = "/uploads", consumes = "application/json")
    ResponseEntity<UploadTicketView> upload(@RequestBody UploadRequest req, HttpServletRequest http) {
        ApiKeyPrincipal p = ApiKeyInterceptor.principal(http);
        limiter.validate(p.sellerId());
        ImageUploadTicket t = protocol.createImageUpload(
                new ListingCaller(p.sellerId(), ClientType.API, p.prefix(), p.scopes(), null, null),
                req == null ? null : req.contentType(),
                req == null || req.contentLength() == null ? 0 : req.contentLength());
        return ResponseEntity.status(HttpStatus.CREATED).body(UploadTicketView.of(t));
    }
}
