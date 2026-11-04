package com.yuanyuan.web.admin.fulfillment;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.LookupVoucherQuery;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.RedeemCommand;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.RedemptionQuery;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.VoucherLookupView;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台“核销台”（专题“虚拟商品与租赁”“核销流程”；迭代 5 切片 5A，变更 iteration-5 #5、#25）：门店选择、扫码（扫码枪输入动态核销码）
 * 或备用码 + 手机后 4 位查券 → 确认次数核销（requestId 幂等）→ 撤销时限内撤销；核销记录。权限 fulfillment:voucher:redeem；
 * 核销与撤销记审计（只含券号与次数，不含买家信息）。一期自营 seller_id = 1，核销员按权限，不绑定门店。
 */
@Tag(name = "admin-voucher-desk")
@RestController
@RequestMapping("/api/admin/v1/fulfillment/vouchers")
class VoucherDeskAdminController {

    private static final long SELLER = MerchantApi.SELF_SELLER_ID;

    private final SellerFulfillmentApi seller;
    private final MerchantApi merchants;
    private final AuditApi audit;
    private final VoucherLookupRateLimiter lookupLimiter;

    VoucherDeskAdminController(
            SellerFulfillmentApi seller,
            MerchantApi merchants,
            AuditApi audit,
            VoucherLookupRateLimiter lookupLimiter) {
        this.seller = seller;
        this.merchants = merchants;
        this.audit = audit;
        this.lookupLimiter = lookupLimiter;
    }

    record DeskStore(String id, String name, String address, String timezone) {}

    record VoucherLookupRequest(String storeId, String redeemToken, String backupCode, String phoneLast4) {
        @Override
        public String toString() {
            return "VoucherLookupRequest[storeId=" + storeId + "]";
        }
    }

    record VoucherLookupResponse(
            String voucherNo,
            String orderNo,
            String title,
            String buyerMasked,
            int totalUses,
            int usedUses,
            int remainingUses,
            int maxUsesPerRedemption,
            Instant validTo,
            boolean storeEligible,
            boolean redeemable,
            String reason) {
        static VoucherLookupResponse of(VoucherLookupView v) {
            return new VoucherLookupResponse(
                    v.voucherNo(),
                    v.orderNo(),
                    v.title(),
                    v.buyerMasked(),
                    v.totalUses(),
                    v.usedUses(),
                    v.remainingUses(),
                    v.maxUsesPerRedemption(),
                    v.validTo(),
                    v.storeEligible(),
                    v.redeemable(),
                    v.reason());
        }
    }

    record VoucherRedeemRequest(String requestId, String voucherNo, String storeId, int uses, String deviceId) {}

    record VoucherRedemptionResponse(
            String redemptionNo, String voucherNo, String storeId, int uses, Instant redeemedAt, Instant reversedAt) {}

    record VoucherRedemptionRow(
            String redemptionNo,
            String voucherNo,
            String orderNo,
            String title,
            String storeId,
            String storeName,
            int uses,
            String operatorId,
            Instant redeemedAt,
            Instant reversedAt,
            boolean reversible) {}

    @Operation(summary = "可核销门店（启用的门店）")
    @RequirePermission(Permissions.FULFILLMENT_VOUCHER_REDEEM)
    @GetMapping("/stores")
    List<DeskStore> stores() {
        return merchants.listStores(SELLER, true).stream()
                .map(s -> new DeskStore(String.valueOf(s.id()), s.name(), s.displayAddress(), s.timezone()))
                .toList();
    }

    @Operation(summary = "查券：动态核销码，或 8 位备用码 + 买家手机号后 4 位（每名员工每分钟限 30 次，超限 429，防枚举券码）")
    @RequirePermission(Permissions.FULFILLMENT_VOUCHER_REDEEM)
    @PostMapping("/lookup")
    VoucherLookupResponse lookup(@RequestBody VoucherLookupRequest req, HttpServletRequest http) {
        lookupLimiter.check(Auth.admin(http).accountId());
        return VoucherLookupResponse.of(seller.lookupVoucher(new LookupVoucherQuery(
                SELLER, id(req.storeId(), "storeId"), req.redeemToken(), req.backupCode(), req.phoneLast4())));
    }

    @Operation(summary = "核销（requestId 幂等；条件更新扣次数，影响 0 行即拒绝）")
    @RequirePermission(Permissions.FULFILLMENT_VOUCHER_REDEEM)
    @PostMapping("/redeem")
    VoucherRedemptionResponse redeem(@RequestBody VoucherRedeemRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        var r = seller.redeem(new RedeemCommand(
                req.requestId(),
                SELLER,
                req.voucherNo(),
                id(req.storeId(), "storeId"),
                req.uses(),
                operator,
                req.deviceId()));
        record(
                http,
                operator,
                "fulfillment:voucher:redeem",
                r.voucherNo(),
                Map.of("redemptionNo", r.redemptionNo(), "uses", r.uses(), "storeId", r.storeId()));
        return new VoucherRedemptionResponse(
                r.redemptionNo(), r.voucherNo(), String.valueOf(r.storeId()), r.uses(), r.redeemedAt(), r.reversedAt());
    }

    @Operation(summary = "撤销误核销（撤销时限内，默认 10 分钟；超时由客服处理）")
    @RequirePermission(Permissions.FULFILLMENT_VOUCHER_REDEEM)
    @PostMapping("/redemptions/{redemptionNo}/reverse")
    void reverse(@PathVariable String redemptionNo, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        seller.reverseRedemption(SELLER, redemptionNo, operator);
        record(http, operator, "fulfillment:voucher:reverse", redemptionNo, Map.of());
    }

    @Operation(summary = "核销记录（按核销时间倒序）")
    @RequirePermission(Permissions.FULFILLMENT_VOUCHER_REDEEM)
    @GetMapping("/redemptions")
    PageResult<VoucherRedemptionRow> redemptions(
            @RequestParam(required = false) String storeId,
            @RequestParam(required = false) String voucherNo,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return seller.listRedemptions(new RedemptionQuery(
                        SELLER,
                        storeId == null || storeId.isBlank() ? null : id(storeId, "storeId"),
                        voucherNo,
                        new PageQuery(page, size)))
                .map(r -> new VoucherRedemptionRow(
                        r.redemptionNo(),
                        r.voucherNo(),
                        r.orderNo(),
                        r.title(),
                        String.valueOf(r.storeId()),
                        r.storeName(),
                        r.uses(),
                        String.valueOf(r.operatorId()),
                        r.redeemedAt(),
                        r.reversedAt(),
                        r.reversible()));
    }

    static long id(String v, String field) {
        try {
            return Long.parseLong(v == null ? "" : v.trim());
        } catch (NumberFormatException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.fieldInvalid", field));
        }
    }

    private void record(
            HttpServletRequest http, long operator, String action, String target, Map<String, Object> detail) {
        audit.record(new AuditApi.AuditRecordCommand(
                null, "ADMIN", operator, SELLER, action, "VOUCHER", target, detail, null, http.getRemoteAddr()));
    }
}
