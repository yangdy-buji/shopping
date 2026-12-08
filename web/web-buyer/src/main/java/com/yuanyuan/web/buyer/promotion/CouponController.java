package com.yuanyuan.web.buyer.promotion;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.promotion.api.BuyerCouponApi;
import com.yuanyuan.promotion.api.CouponTab;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import com.yuanyuan.web.buyer.site.StatusTexts;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 买家券（设计“营销与优惠·接口与事件”买家行；买家端“领券中心、商品页可领券、我的优惠券”）：可领券与活动标签游客可看（claimed 只对登录买家有意义），
 * 领取、兑换优惠码与我的券需登录。id 与金额以字符串收发；领取与兑换的幂等键为 requestId，缺省取请求头 Idempotency-Key。
 */
@Tag(name = "buyer-coupon")
@RestController
@RequestMapping("/api/buyer/v1")
class CouponController {

    static final String DEVICE_COOKIE = "SHOP_DID";

    private final BuyerCouponApi coupons;

    CouponController(BuyerCouponApi coupons) {
        this.coupons = coupons;
    }

    record CouponMoney(String amount, String currency) {
        static CouponMoney of(Money m) {
            return m == null
                    ? null
                    : new CouponMoney(m.toPlainString(), m.currency().getCurrencyCode());
        }
    }

    record ClaimableCouponItem(
            String templateId,
            String name,
            String type,
            CouponMoney faceValue,
            String percentOff,
            CouponMoney maxDiscount,
            CouponMoney threshold,
            String validityText,
            String termsVersion,
            boolean claimed) {}

    record BuyerCouponItem(
            String couponId,
            String templateId,
            String name,
            String type,
            String purpose,
            String source,
            CouponMoney faceValue,
            String percentOff,
            CouponMoney maxDiscount,
            CouponMoney threshold,
            String scopeText,
            Instant validFrom,
            Instant validTo,
            String status,
            String usedOrderNo,
            String termsVersion,
            boolean expiringSoon,
            String statusText) {}

    /** 适用范围摘要（与活动详情同一结构；id 为字符串）。allItems = 不限商品（排除仍生效）。 */
    record CouponScope(
            boolean allItems,
            List<String> categoryIds,
            List<String> brandIds,
            List<String> productIds,
            List<String> excludeProductIds,
            List<String> fulfillmentTypes) {}

    /**
     * 券详情（cn-#56）：“我的券”列表项的全部字段，加适用范围摘要与适用商品入口。
     *
     * @param qualifyingItemsPath 适用商品列表（搜索按券筛选，与活动详情的同名字段同一写法）
     */
    record BuyerCouponDetail(
            String couponId,
            String templateId,
            String name,
            String type,
            String purpose,
            String source,
            CouponMoney faceValue,
            String percentOff,
            CouponMoney maxDiscount,
            CouponMoney threshold,
            String scopeText,
            Instant validFrom,
            Instant validTo,
            String status,
            String usedOrderNo,
            String termsVersion,
            boolean expiringSoon,
            CouponScope scope,
            String qualifyingItemsPath,
            String statusText) {}

    record CouponClaimRequest(String templateId, String requestId) {}

    record CouponRedeemRequest(String code, String requestId, String challengeToken) {}

    record PromotionTagItem(String promotionId, String type, String text, String termsVersion) {}

    @Operation(summary = "可领的券（offerId 为空为领券中心，否则为商品页该商品可用的券）")
    @GetMapping("/coupons/claimable")
    List<ClaimableCouponItem> claimable(@RequestParam(required = false) String offerId, HttpServletRequest http) {
        Long buyerId = Auth.current(http)
                .filter(SessionPrincipal::isBuyer)
                .map(SessionPrincipal::accountId)
                .orElse(null);
        return coupons
                .listClaimable(buyerId, offerId == null || offerId.isBlank() ? null : id(offerId, "offerId"))
                .stream()
                .map(c -> new ClaimableCouponItem(
                        String.valueOf(c.templateId()),
                        c.name(),
                        c.type().name(),
                        CouponMoney.of(c.faceValue()),
                        plain(c.percentOff()),
                        CouponMoney.of(c.maxDiscount()),
                        CouponMoney.of(c.threshold()),
                        c.validityText(),
                        c.termsVersion(),
                        c.claimed()))
                .toList();
    }

    @Operation(summary = "领券（幂等键 requestId 或 Idempotency-Key；超每人限领 PROMO_CLAIM_LIMIT，领完 PROMO_TEMPLATE_EXHAUSTED）")
    @BuyerOnly
    @PostMapping("/coupons/claim")
    BuyerCouponItem claim(
            @RequestBody CouponClaimRequest req,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long buyerId = Auth.buyer(http).accountId();
        return item(coupons.claim(new BuyerCouponApi.ClaimCommand(
                requestId(req.requestId(), idempotencyKey),
                buyerId,
                id(req.templateId(), "templateId"),
                client(http))));
    }

    @Operation(summary = "兑换优惠码为可用券（输错过多 PROMO_CODE_CHALLENGE_REQUIRED，无效 PROMO_CODE_INVALID）")
    @BuyerOnly
    @PostMapping("/coupons/redeem")
    BuyerCouponItem redeem(
            @RequestBody CouponRedeemRequest req,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long buyerId = Auth.buyer(http).accountId();
        if (req.code() == null || req.code().isBlank() || req.code().length() > 32) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.enterAValidPromoCode"));
        }
        return item(coupons.redeemCode(new BuyerCouponApi.RedeemCodeCommand(
                requestId(req.requestId(), idempotencyKey), buyerId, req.code(), client(http), req.challengeToken())));
    }

    @Operation(summary = "我的券：AVAILABLE / USED / EXPIRED")
    @BuyerOnly
    @GetMapping("/coupons")
    PageResult<BuyerCouponItem> mine(
            @RequestParam(defaultValue = "AVAILABLE") String tab,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest http) {
        long buyerId = Auth.buyer(http).accountId();
        CouponTab t;
        try {
            t = CouponTab.valueOf(tab);
        } catch (IllegalArgumentException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.tabIsInvalidLower"));
        }
        return coupons.myCoupons(buyerId, t, new PageQuery(page, Math.min(size, 50)))
                .map(CouponController::item);
    }

    @Operation(summary = "券详情（只能看自己的券；不存在或不是本人的 404）")
    @BuyerOnly
    @GetMapping("/coupons/{couponId}")
    BuyerCouponDetail detail(@PathVariable String couponId, HttpServletRequest http) {
        long buyerId = Auth.buyer(http).accountId();
        long id;
        try {
            id = Long.parseLong(couponId);
        } catch (NumberFormatException e) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
        BuyerCouponApi.CouponDetailView v =
                coupons.couponDetail(buyerId, id).orElseThrow(() -> new BizException(CommonError.COMMON_NOT_FOUND));
        BuyerCouponApi.ScopeSummary s = v.scope();
        BuyerCouponItem i = item(v.coupon());
        return new BuyerCouponDetail(
                i.couponId(),
                i.templateId(),
                i.name(),
                i.type(),
                i.purpose(),
                i.source(),
                i.faceValue(),
                i.percentOff(),
                i.maxDiscount(),
                i.threshold(),
                i.scopeText(),
                i.validFrom(),
                i.validTo(),
                i.status(),
                i.usedOrderNo(),
                i.termsVersion(),
                i.expiringSoon(),
                new CouponScope(
                        s.allItems(),
                        ids(s.categoryIds()),
                        ids(s.brandIds()),
                        ids(s.productIds()),
                        ids(s.excludeProductIds()),
                        s.fulfillmentTypes().stream().sorted().toList()),
                "/search?coupon=" + i.templateId(),
                i.statusText());
    }

    private static List<String> ids(java.util.Set<Long> ids) {
        return ids.stream().sorted().map(String::valueOf).toList();
    }

    @Operation(summary = "活动标签（详情页、列表页；offerIds 逗号分隔，最多 500）")
    @GetMapping("/promotions/tags")
    Map<String, List<PromotionTagItem>> tags(@RequestParam String offerIds) {
        List<Long> ids = new ArrayList<>();
        for (String s : Arrays.asList(offerIds.split(","))) {
            if (!s.isBlank()) {
                ids.add(id(s.trim(), "offerIds"));
            }
        }
        if (ids.size() > 500) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.atMost500OffersPer"));
        }
        Map<String, List<PromotionTagItem>> out = new LinkedHashMap<>();
        coupons.promotionTags(ids)
                .forEach((k, v) -> out.put(
                        String.valueOf(k),
                        v.stream()
                                .map(t -> new PromotionTagItem(
                                        String.valueOf(t.promotionId()),
                                        t.type().name(),
                                        t.text(),
                                        t.termsVersion()))
                                .toList()));
        return out;
    }

    static BuyerCouponItem item(BuyerCouponApi.CouponView c) {
        return new BuyerCouponItem(
                String.valueOf(c.couponId()),
                String.valueOf(c.templateId()),
                c.name(),
                c.type().name(),
                c.purpose().name(),
                c.source().name(),
                CouponMoney.of(c.faceValue()),
                plain(c.percentOff()),
                CouponMoney.of(c.maxDiscount()),
                CouponMoney.of(c.threshold()),
                c.scopeText(),
                c.validFrom(),
                c.validTo(),
                c.status().name(),
                c.usedOrderNo(),
                c.termsVersion(),
                c.expiringSoon(),
                StatusTexts.coupon(c.status().name()));
    }

    private static String plain(BigDecimal v) {
        return v == null ? null : v.stripTrailingZeros().toPlainString();
    }

    private static String requestId(String requestId, String header) {
        String r = requestId != null && !requestId.isBlank() ? requestId : header;
        if (r == null || r.isBlank() || r.length() > 64) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.requestIdUpTo64"));
        }
        return r;
    }

    private static PromotionCalcApi.ClientContext client(HttpServletRequest http) {
        String device = null;
        if (http.getCookies() != null) {
            for (Cookie c : http.getCookies()) {
                if (DEVICE_COOKIE.equals(c.getName())) {
                    device = c.getValue();
                }
            }
        }
        return new PromotionCalcApi.ClientContext(device, http.getRemoteAddr());
    }

    private static long id(String s, String field) {
        try {
            long v = Long.parseLong(s);
            if (v <= 0) {
                throw new NumberFormatException();
            }
            return v;
        } catch (NumberFormatException | NullPointerException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.fieldInvalid", field));
        }
    }
}
