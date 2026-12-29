package com.yuanyuan.web.seller;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.merchant.api.SellerAccountApi.StaffSession;
import com.yuanyuan.merchant.api.SellerOnboardingApi;
import com.yuanyuan.merchant.api.SellerOnboardingApi.SellerDisclosure;
import com.yuanyuan.merchant.api.SellerPermissions;
import com.yuanyuan.payment.api.PaymentError;
import com.yuanyuan.payment.api.SellerApplymentApi;
import com.yuanyuan.payment.api.SellerApplymentApi.SellerApplymentForm;
import com.yuanyuan.payment.api.SellerApplymentApi.SellerApplymentView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 中国站入驻商家开通微信支付收款（iteration-5 #1072）：商家在这里填资料，平台直接转给微信支付，图片、证件号、银行账号都不留。
 * 执照号和名称取平台审核通过的资料，不能另填，收款的和入驻的必须是同一个主体。
 */
@Tag(name = "seller-settlement")
@RestController
@RequestMapping("/api/seller/v1/settlement/applyment")
@RequirePermission(SellerPermissions.PROFILE)
class SellerApplymentController {

    private final SellerApplymentApi applyments;
    private final SellerOnboardingApi onboarding;
    private final MerchantApi merchants;
    private final SellerAudit audit;
    private final String storeUrl;

    SellerApplymentController(
            SellerApplymentApi applyments,
            SellerOnboardingApi onboarding,
            MerchantApi merchants,
            SellerAudit audit,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String storeUrl) {
        this.applyments = applyments;
        this.onboarding = onboarding;
        this.merchants = merchants;
        this.audit = audit;
        this.storeUrl = storeUrl;
    }

    /**
     * @param status NONE 没提交过 / SUBMITTING 上次提交没确认结果，可再交 / REVIEWING / NEED_VERIFY / NEED_SIGN / REJECTED 可再交 / ACTIVE / DISABLED
     * @param licenseName 执照名称，取审核通过的资料
     * @param licenseNumber 统一社会信用代码，取审核通过的资料
     * @param actionUrl 要商家用微信扫码打开的页面
     * @param notes 微信支付的说明：驳回原因、验证打款信息
     * @param banks 开户银行的可选项
     */
    record SellerApplymentJson(
            String status,
            String licenseName,
            String licenseNumber,
            @Schema(nullable = true) String accountTail,
            @Schema(nullable = true) String actionUrl,
            List<String> notes,
            @Schema(nullable = true) Instant submittedAt,
            List<String> banks) {}

    /** @param content base64 编码的 jpg 或 png，解码后 2 MB 以内 */
    record ApplymentImageRequest(byte[] content) {

        @Override
        public String toString() {
            return "ApplymentImageRequest[***]";
        }
    }

    record ApplymentImageJson(String imageId) {}

    /** 图片是上传后拿到的 imageId；日期为 yyyy-MM-dd，长期有效的不填截止日期。 */
    record SellerApplymentRequest(
            boolean company,
            String shortName,
            String licenseImage,
            String licenseAddress,
            String licenseFrom,
            String licenseTo,
            String personName,
            String idNumber,
            String idFrontImage,
            String idBackImage,
            String idFrom,
            String idTo,
            boolean corporateAccount,
            String bank,
            String branch,
            String accountName,
            String accountNumber,
            String contactPhone) {

        @Override
        public String toString() {
            return "SellerApplymentRequest[***]";
        }
    }

    @Operation(operationId = "sellerApplyment", summary = "开通微信支付收款的进度；没有结果时向微信支付核对")
    @GetMapping
    SellerApplymentJson current(HttpServletRequest http) {
        long sellerId = marketplaceSeller(http);
        return json(sellerId, applyments.refreshApplyment(sellerId).orElse(null));
    }

    @Operation(operationId = "sellerApplymentImage", summary = "上传一张证件图片，直接转给微信支付，平台不保存")
    @PostMapping("/images")
    ApplymentImageJson upload(@RequestBody ApplymentImageRequest req, HttpServletRequest http) {
        marketplaceSeller(http);
        return new ApplymentImageJson(applyments.uploadImage(req.content()));
    }

    @Operation(operationId = "sellerApplymentSubmit", summary = "提交开户资料，或被驳回后改了再交")
    @PostMapping
    SellerApplymentJson submit(@RequestBody SellerApplymentRequest r, HttpServletRequest http) {
        long sellerId = marketplaceSeller(http);
        StaffSession staff = SellerSessions.current(http);
        SellerDisclosure d = approved(sellerId);
        SellerApplymentView v = applyments.submitApplyment(
                sellerId,
                staff.staffId(),
                new SellerApplymentForm(
                        r.company(),
                        r.shortName(),
                        r.licenseImage(),
                        d.registrationNo(),
                        d.legalName(),
                        r.licenseAddress(),
                        r.licenseFrom(),
                        validTo(r.licenseTo()),
                        r.personName(),
                        r.idNumber(),
                        r.idFrontImage(),
                        r.idBackImage(),
                        r.idFrom(),
                        validTo(r.idTo()),
                        r.corporateAccount(),
                        r.bank(),
                        r.branch(),
                        r.accountName(),
                        r.accountNumber(),
                        r.contactPhone(),
                        d.shopName(),
                        storeUrl));
        audit.record(
                http,
                "seller:applyment:submit",
                "SELLER",
                String.valueOf(sellerId),
                Map.of("applymentNo", v.applymentNo()));
        return json(sellerId, v);
    }

    /** 联营商家的货款由平台线下付，不用开通。 */
    private long marketplaceSeller(HttpServletRequest http) {
        long sellerId = SellerSessions.current(http).sellerId();
        if (!applyments.available() || !needed(merchants, sellerId)) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
        return sellerId;
    }

    static boolean needed(MerchantApi merchants, long sellerId) {
        return merchants.getSeller(sellerId).cooperationMode() == CooperationMode.MARKETPLACE;
    }

    private static String validTo(String date) {
        return date == null || date.isBlank() ? SellerApplymentApi.LONG_TERM : date;
    }

    private SellerDisclosure approved(long sellerId) {
        return onboarding
                .disclosure(sellerId)
                .orElseThrow(() -> new BizException(PaymentError.PAY_SELLER_ACCOUNT_NOT_READY));
    }

    private SellerApplymentJson json(long sellerId, SellerApplymentView v) {
        SellerDisclosure d = approved(sellerId);
        return new SellerApplymentJson(
                v == null ? "NONE" : v.status(),
                d.legalName(),
                d.registrationNo(),
                v == null ? null : v.accountTail(),
                v == null ? null : v.actionUrl(),
                v == null ? List.of() : v.notes(),
                v == null ? null : v.submittedAt(),
                SellerApplymentApi.BANKS);
    }
}
