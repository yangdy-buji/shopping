package com.yuanyuan.web.seller;

import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.SellerAccountApi;
import com.yuanyuan.merchant.api.SellerAccountApi.StaffSession;
import com.yuanyuan.merchant.api.SellerPermissions;
import com.yuanyuan.payment.api.SellerPayoutApi;
import com.yuanyuan.payment.api.SellerPayoutApi.SellerOnboardingRequest;
import com.yuanyuan.payment.api.SellerPayoutApi.SellerPayoutAccount;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 商家的渠道收款账户（iteration-5 #1068）：开户在 Stripe 的页面上完成，身份材料与银行账户不经过平台。 */
@Tag(name = "seller-settlement")
@RestController
@RequestMapping("/api/seller/v1/settlement/payout-account")
@RequirePermission(SellerPermissions.SETTLEMENT)
class SellerPayoutController {

    private final SellerPayoutApi payouts;
    private final SellerAccountApi accounts;
    private final SellerAudit audit;
    private final String baseUrl;

    SellerPayoutController(
            SellerPayoutApi payouts,
            SellerAccountApi accounts,
            SellerAudit audit,
            @Value("${shop.seller.base-url:http://localhost:8003}") String baseUrl) {
        this.payouts = payouts;
        this.accounts = accounts;
        this.audit = audit;
        this.baseUrl = baseUrl;
    }

    /**
     * @param available 本站点是否用在线收款账户；false 时平台线下打款
     * @param status NONE 没开户 / ONBOARDING 资料没交齐 / REVIEWING 审核中 / ACTIVE 可收款 / DISABLED 停用
     */
    record SellerPayoutAccountJson(boolean available, String status) {}

    record SellerPayoutLinkJson(String url) {}

    @Operation(operationId = "sellerPayoutAccount", summary = "收款账户状态；还不能收款时向渠道核对最新状态")
    @GetMapping
    SellerPayoutAccountJson account(HttpServletRequest http) {
        if (!payouts.available()) {
            return new SellerPayoutAccountJson(false, "NONE");
        }
        long sellerId = SellerSessions.current(http).sellerId();
        Optional<SellerPayoutAccount> a = payouts.account(sellerId);
        if (a.isPresent() && !a.get().active()) {
            a = payouts.refreshAccount(sellerId);
        }
        return new SellerPayoutAccountJson(
                true, a.map(SellerPayoutAccount::status).orElse("NONE"));
    }

    @Operation(operationId = "sellerPayoutOnboarding", summary = "取渠道开户页的一次性链接，几分钟内有效；没有账户时先建")
    @PostMapping("/onboarding")
    @RequirePermission(SellerPermissions.PROFILE)
    SellerPayoutLinkJson onboarding(HttpServletRequest http) {
        StaffSession s = SellerSessions.current(http);
        String email = accounts.listStaff(s.sellerId()).stream()
                .filter(v -> v.staffId() == s.staffId())
                .map(SellerAccountApi.StaffView::email)
                .findFirst()
                .orElseThrow();
        String url = payouts.startOnboarding(new SellerOnboardingRequest(
                s.sellerId(),
                email,
                s.sellerName(),
                SiteContext.country(),
                baseUrl + "/settlement?payout=done",
                baseUrl + "/settlement?payout=retry"));
        audit.record(http, "seller:payout-account:onboarding", "SELLER", String.valueOf(s.sellerId()), Map.of());
        return new SellerPayoutLinkJson(url);
    }
}
