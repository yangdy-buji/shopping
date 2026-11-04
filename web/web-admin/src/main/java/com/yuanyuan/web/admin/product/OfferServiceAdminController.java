package com.yuanyuan.web.admin.product;

import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.product.api.OfferSellerApi;
import com.yuanyuan.product.api.OfferSellerApi.OfferServiceBinding;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 商品搭配服务 offer_service（专题“增值服务”；迭代 6 切片 6A）：INCLUDED / OPTIONAL、互斥组、依赖上门服务。权限 product:offer，记审计。 */
@Tag(name = "admin-offer-services")
@RestController
@RequestMapping("/api/admin/v1/offers/{offerId}/services")
class OfferServiceAdminController {

    private static final long SELLER = MerchantApi.SELF_SELLER_ID;

    private final OfferSellerApi offers;
    private final AuditApi audit;

    OfferServiceAdminController(OfferSellerApi offers, AuditApi audit) {
        this.offers = offers;
        this.audit = audit;
    }

    record OfferServiceBindingItem(
            String serviceOfferId, String mode, String exclusiveGroup, boolean requiresOnSite, int sortOrder) {}

    @Operation(operationId = "adminOfferServicesList", summary = "搭配服务列表")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    @GetMapping
    List<OfferServiceBindingItem> list(@PathVariable long offerId) {
        return offers.listOfferServices(SELLER, offerId).stream()
                .map(b -> new OfferServiceBindingItem(
                        String.valueOf(b.serviceOfferId()),
                        b.mode(),
                        b.exclusiveGroup(),
                        b.requiresOnSite(),
                        b.sortOrder()))
                .toList();
    }

    @Operation(operationId = "adminOfferServicesSave", summary = "保存搭配服务（整体替换）")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    @PutMapping
    void save(@PathVariable long offerId, @RequestBody List<OfferServiceBindingItem> items, HttpServletRequest http) {
        offers.saveOfferServices(
                SELLER,
                offerId,
                items.stream()
                        .map(i -> new OfferServiceBinding(
                                Long.parseLong(i.serviceOfferId()),
                                i.mode(),
                                i.exclusiveGroup(),
                                i.requiresOnSite(),
                                i.sortOrder()))
                        .toList());
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                Auth.admin(http).accountId(),
                SELLER,
                "product:offer:services",
                "OFFER",
                String.valueOf(offerId),
                Map.of("count", items.size()),
                null,
                http.getRemoteAddr()));
    }
}
