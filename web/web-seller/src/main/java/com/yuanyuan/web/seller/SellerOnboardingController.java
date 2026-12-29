package com.yuanyuan.web.seller;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantError;
import com.yuanyuan.merchant.api.SellerAccountApi.StaffSession;
import com.yuanyuan.merchant.api.SellerOnboardingApi;
import com.yuanyuan.merchant.api.SellerOnboardingApi.ApplicationView;
import com.yuanyuan.merchant.api.SellerOnboardingApi.ProfileReview;
import com.yuanyuan.merchant.api.SellerOnboardingApi.SellerProfile;
import com.yuanyuan.merchant.api.SellerPermissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 入驻资料：首次入驻与之后的资料变更都走这里，提交后由平台审核（变更 iteration-5 #1065）。 */
@Tag(name = "seller-onboarding")
@RestController
@RequestMapping("/api/seller/v1/onboarding")
@RequirePermission(SellerPermissions.PROFILE)
class SellerOnboardingController {

    static final long MAX_BYTES = 10L * 1024 * 1024;
    private static final Duration TTL = Duration.ofMinutes(10);
    private static final Map<String, String> TYPES = Map.of(
            "application/pdf", "pdf",
            "image/png", "png",
            "image/jpeg", "jpg",
            "image/webp", "webp");

    private final SellerOnboardingApi onboarding;
    private final ObjectProvider<ObjectStorage> storage;
    private final SellerAudit audit;
    private final TransactionTemplate tx;

    SellerOnboardingController(
            SellerOnboardingApi onboarding,
            ObjectProvider<ObjectStorage> storage,
            SellerAudit audit,
            TransactionTemplate tx) {
        this.onboarding = onboarding;
        this.storage = storage;
        this.audit = audit;
        this.tx = tx;
    }

    /**
     * @param application 最近一次提交，没提交过为空；收款账号只有后四位，原样提交表示不改
     * @param review 资料定期复核的到期情况，没通过审核时为空
     */
    record OnboardingState(
            @Schema(nullable = true) SellerApplicationJson application,
            @Schema(nullable = true) ProfileReview review) {}

    /** @param status SUBMITTED / APPROVED / REJECTED */
    record SellerApplicationJson(
            String applicationId,
            String kind,
            String status,
            SellerProfile profile,
            Instant submittedAt,
            Instant reviewedAt,
            String reviewNote) {}

    record DocumentUploadRequest(String contentType, Long contentLength) {}

    /** @param headers 上传时必须原样带上的请求头 */
    record DocumentUploadTicket(String key, String url, Map<String, String> headers) {}

    record DocumentUrl(String url) {}

    @Operation(operationId = "sellerOnboarding", summary = "最近一次提交的资料与审核结果")
    @GetMapping
    OnboardingState current(HttpServletRequest http) {
        return state(SellerSessions.current(http).sellerId());
    }

    private OnboardingState state(long sellerId) {
        return new OnboardingState(
                onboarding
                        .latest(sellerId)
                        .map(SellerOnboardingController::json)
                        .orElse(null),
                onboarding.profileReview(sellerId).orElse(null));
    }

    @Operation(operationId = "sellerProfileConfirm", summary = "确认资料没有变化（定期复核）；因逾期被暂停的同时恢复经营")
    @PostMapping("/confirm")
    OnboardingState confirm(HttpServletRequest http) {
        long sellerId = SellerSessions.current(http).sellerId();
        return tx.execute(st -> {
            onboarding.confirmProfile(sellerId);
            audit.record(http, "merchant:profile:confirm", "SELLER", String.valueOf(sellerId), Map.of());
            return state(sellerId);
        });
    }

    @Operation(operationId = "sellerOnboardingSubmit", summary = "提交资料，等平台审核；审核中不能再提交")
    @PostMapping
    SellerApplicationJson submit(@RequestBody SellerProfile profile, HttpServletRequest http) {
        StaffSession s = SellerSessions.current(http);
        requireUploaded(profile);
        return json(tx.execute(st -> {
            ApplicationView a = onboarding.submit(s.sellerId(), s.staffId(), profile);
            audit.record(
                    http,
                    "merchant:application:submit",
                    "SELLER_APPLICATION",
                    String.valueOf(a.applicationId()),
                    Map.of("kind", a.kind()));
            return a;
        }));
    }

    @Operation(operationId = "sellerDocumentUpload", summary = "资质材料的直传地址（PDF 或图片，10 MB 以内）")
    @PostMapping("/documents")
    DocumentUploadTicket upload(@RequestBody DocumentUploadRequest req, HttpServletRequest http) {
        String ext = req.contentType() == null ? null : TYPES.get(req.contentType());
        Long length = req.contentLength();
        if (ext == null || length == null || length <= 0 || length > MAX_BYTES) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        String key =
                SellerOnboardingApi.documentPrefix(SellerSessions.current(http).sellerId())
                        + UUID.randomUUID().toString().replace("-", "")
                        + "."
                        + ext;
        return new DocumentUploadTicket(
                key,
                storage().presignPut(key, req.contentType(), length, TTL).url(),
                Map.of("Content-Type", req.contentType(), "Content-Length", String.valueOf(length)));
    }

    @Operation(operationId = "sellerDocumentUrl", summary = "查看自己上传的材料（10 分钟有效）")
    @GetMapping("/documents")
    DocumentUrl view(@RequestParam String key, HttpServletRequest http) {
        // 只能看自己商家目录下的文件；路径里不允许再有斜杠或点段
        String prefix =
                SellerOnboardingApi.documentPrefix(SellerSessions.current(http).sellerId());
        if (!key.startsWith(prefix) || !key.substring(prefix.length()).matches("[0-9a-f]{32}\\.[a-z]{3,4}")) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
        return new DocumentUrl(storage().presignGet(key, TTL).url());
    }

    /** 材料引用了却没传上来时当场告诉商家，不留到审核时才发现。 */
    private void requireUploaded(SellerProfile profile) {
        if (profile.documents() == null) {
            return;
        }
        for (SellerOnboardingApi.SellerDocument d : profile.documents()) {
            if (d == null || d.key() == null || !storage().exists(d.key())) {
                throw new BizException(
                        MerchantError.MERCHANT_APPLICATION_INVALID,
                        MerchantError.MERCHANT_APPLICATION_INVALID.defaultMessage(),
                        Map.of("field", "documents"));
            }
        }
    }

    private ObjectStorage storage() {
        ObjectStorage s = storage.getIfAvailable();
        if (s == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        return s;
    }

    private static SellerApplicationJson json(ApplicationView a) {
        return new SellerApplicationJson(
                String.valueOf(a.applicationId()),
                a.kind(),
                a.status(),
                a.profile(),
                a.submittedAt(),
                a.reviewedAt(),
                a.reviewNote());
    }
}
