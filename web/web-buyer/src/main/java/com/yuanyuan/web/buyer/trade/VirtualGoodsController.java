package com.yuanyuan.web.buyer.trade;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.CredentialBrief;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.VoucherView;
import com.yuanyuan.trade.api.BuyerOrderApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 买家端服务券与数字凭证（专题“虚拟商品与租赁”；买家端“我的服务券”、订单详情查看券 / 凭证；迭代 5 切片 5A，变更 iteration-5 #24）。
 * 只返回本人的券与凭证。动态核销码与凭证内容不缓存（Cache-Control: no-store）；凭证查看须带二次验证令牌（/auth/step-up）。
 */
@Tag(name = "buyer-vouchers")
@RestController
@RequestMapping("/api/buyer/v1")
@BuyerOnly
class VirtualGoodsController {

    static final Set<String> TABS = Set.of("ACTIVE", "USED", "CLOSED", "ALL");

    private final BuyerFulfillmentApi fulfillment;
    private final BuyerOrderApi orders;

    VirtualGoodsController(BuyerFulfillmentApi fulfillment, BuyerOrderApi orders) {
        this.fulfillment = fulfillment;
        this.orders = orders;
    }

    /**
     * @param status UNUSED / PARTIALLY_USED / USED_UP / REFUNDED / EXPIRED
     * @param refundPolicy ANYTIME / EXPIRE_AUTO_REFUND / NON_REFUNDABLE
     */
    record VoucherResponse(
            String voucherNo,
            String orderNo,
            String itemId,
            String title,
            int totalUses,
            int usedUses,
            int remainingUses,
            int frozenUses,
            int refundedUses,
            int expiredUses,
            String status,
            boolean refunding,
            boolean redeemable,
            Instant validFrom,
            Instant validTo,
            boolean allStores,
            String refundPolicy,
            Instant createdAt) {
        static VoucherResponse of(VoucherView v) {
            return new VoucherResponse(
                    v.voucherNo(),
                    v.orderNo(),
                    String.valueOf(v.itemId()),
                    v.title(),
                    v.totalUses(),
                    v.usedUses(),
                    v.remainingUses(),
                    v.frozenUses(),
                    v.refundedUses(),
                    v.expiredUses(),
                    v.status(),
                    v.refunding(),
                    v.redeemable(),
                    v.validFrom(),
                    v.validTo(),
                    v.allStores(),
                    v.refundPolicy(),
                    v.createdAt());
        }
    }

    record StoreResponse(String id, String name, String address, String timezone) {}

    record RedemptionResponse(
            String redemptionNo, String storeName, int uses, Instant redeemedAt, Instant reversedAt) {}

    record VoucherDetailResponse(
            VoucherResponse voucher, List<StoreResponse> stores, List<RedemptionResponse> redemptions) {}

    record RedeemTokenResponse(
            String voucherNo, String token, Instant expiresAt, String backupCode, int refreshAfterSeconds) {
        @Override
        public String toString() {
            return "RedeemTokenResponse[voucherNo=" + voucherNo + ", token=***, backupCode=***]";
        }
    }

    record CredentialResponse(
            String deliveryNo,
            String orderNo,
            String itemId,
            String title,
            String status,
            boolean viewable,
            Instant sentAt,
            Instant firstViewedAt) {
        static CredentialResponse of(CredentialBrief c) {
            return new CredentialResponse(
                    c.deliveryNo(),
                    c.orderNo(),
                    String.valueOf(c.itemId()),
                    c.title(),
                    c.status(),
                    c.viewable(),
                    c.sentAt(),
                    c.firstViewedAt());
        }
    }

    record CredentialViewRequest(String verificationToken) {
        @Override
        public String toString() {
            return "CredentialViewRequest[verificationToken=***]";
        }
    }

    record CredentialSecretResponse(
            String deliveryNo, String title, String secret, Instant firstViewedAt, int viewCount) {
        @Override
        public String toString() {
            return "CredentialSecretResponse[deliveryNo=" + deliveryNo + ", secret=***]";
        }
    }

    @Operation(summary = "我的服务券：ACTIVE（待使用）/ USED（已用完）/ CLOSED（已过期或已退款）/ ALL")
    @GetMapping("/vouchers")
    PageResult<VoucherResponse> vouchers(
            @RequestParam(defaultValue = "ACTIVE") String tab,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest http) {
        if (!TABS.contains(tab)) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.tabIsInvalidLower"));
        }
        return fulfillment
                .myVouchers(
                        Auth.buyer(http).accountId(),
                        "ALL".equals(tab) ? null : tab,
                        new PageQuery(page, Math.min(size, 50)))
                .map(VoucherResponse::of);
    }

    @Operation(summary = "服务券详情：适用门店与核销记录")
    @GetMapping("/vouchers/{voucherNo}")
    VoucherDetailResponse voucher(@PathVariable String voucherNo, HttpServletRequest http) {
        BuyerFulfillmentApi.VoucherDetailView d =
                fulfillment.voucherDetail(Auth.buyer(http).accountId(), voucherNo);
        return new VoucherDetailResponse(
                VoucherResponse.of(d.voucher()),
                d.stores().stream()
                        .map(s -> new StoreResponse(String.valueOf(s.id()), s.name(), s.address(), s.timezone()))
                        .toList(),
                d.redemptions().stream()
                        .map(r -> new RedemptionResponse(
                                r.redemptionNo(), r.storeName(), r.uses(), r.redeemedAt(), r.reversedAt()))
                        .toList());
    }

    @Operation(summary = "动态核销码（二维码内容，约 90 秒有效，页面每 60 秒刷新）与 8 位备用码")
    @PostMapping("/vouchers/{voucherNo}/redeem-token")
    RedeemTokenResponse redeemToken(@PathVariable String voucherNo, HttpServletRequest http, HttpServletResponse res) {
        BuyerFulfillmentApi.RedeemToken t =
                fulfillment.issueRedeemToken(Auth.buyer(http).accountId(), voucherNo);
        res.setHeader("Cache-Control", "no-store");
        return new RedeemTokenResponse(
                t.voucherNo(), t.token(), t.expiresAt(), t.backupCode(), t.refreshAfterSeconds());
    }

    @Operation(summary = "子单的服务券（订单详情）")
    @GetMapping("/orders/{orderNo}/vouchers")
    List<VoucherResponse> orderVouchers(@PathVariable String orderNo, HttpServletRequest http) {
        long userId = Auth.buyer(http).accountId();
        orders.requireNotDeleted(userId, orderNo);
        return fulfillment.orderVouchers(userId, orderNo).stream()
                .map(VoucherResponse::of)
                .toList();
    }

    @Operation(summary = "子单的数字凭证（不含凭证内容）")
    @GetMapping("/orders/{orderNo}/credentials")
    List<CredentialResponse> orderCredentials(@PathVariable String orderNo, HttpServletRequest http) {
        long userId = Auth.buyer(http).accountId();
        orders.requireNotDeleted(userId, orderNo);
        return fulfillment.orderCredentials(userId, orderNo).stream()
                .map(CredentialResponse::of)
                .toList();
    }

    @Operation(summary = "我的数字凭证（全部订单，不含凭证内容）")
    @GetMapping("/credentials")
    PageResult<CredentialResponse> credentials(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest http) {
        return fulfillment
                .myCredentials(Auth.buyer(http).accountId(), new PageQuery(page, Math.min(size, 50)))
                .map(CredentialResponse::of);
    }

    @Operation(summary = "查看凭证内容（须带二次验证令牌；首次查看后不再支持无理由退款）")
    @PostMapping("/credentials/{deliveryNo}/view")
    CredentialSecretResponse viewCredential(
            @PathVariable String deliveryNo,
            @RequestBody CredentialViewRequest req,
            HttpServletRequest http,
            HttpServletResponse res) {
        BuyerFulfillmentApi.CredentialView v = fulfillment.viewCredential(
                Auth.buyer(http).accountId(), deliveryNo, req == null ? null : req.verificationToken());
        res.setHeader("Cache-Control", "no-store");
        return new CredentialSecretResponse(v.deliveryNo(), v.title(), v.secret(), v.firstViewedAt(), v.viewCount());
    }
}
