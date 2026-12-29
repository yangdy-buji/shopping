package com.yuanyuan.web.buyer.product;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.merchant.api.SellerOnboardingApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.net.URI;
import java.time.Duration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 第三方商家的营业执照公示（中国站，iteration-5 #1073）：只给审核通过的那一份，跳转到限时地址。 */
@Tag(name = "buyer-product")
@RestController
@RequestMapping("/api/buyer/v1/sellers")
class SellerLicenseController {

    private static final Duration TTL = Duration.ofMinutes(10);

    private final SellerOnboardingApi onboarding;
    private final ObjectProvider<ObjectStorage> storage;

    SellerLicenseController(SellerOnboardingApi onboarding, ObjectProvider<ObjectStorage> storage) {
        this.onboarding = onboarding;
        this.storage = storage;
    }

    static String url(long sellerId) {
        return "/api/buyer/v1/sellers/" + sellerId + "/license";
    }

    @Operation(operationId = "sellerLicense", summary = "查看第三方商家的营业执照：跳转到图片或 PDF")
    @PublicEndpoint
    @GetMapping("/{sellerId:\\d+}/license")
    ResponseEntity<Void> license(@PathVariable long sellerId) {
        ObjectStorage st = storage.getIfAvailable();
        String key = st == null ? null : onboarding.licenseFile(sellerId).orElse(null);
        if (key == null) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create(st.presignGet(key, TTL).url()))
                .cacheControl(CacheControl.noStore())
                .build();
    }
}
