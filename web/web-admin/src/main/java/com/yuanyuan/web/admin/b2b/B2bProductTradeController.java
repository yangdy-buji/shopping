package com.yuanyuan.web.admin.b2b;

import static com.yuanyuan.web.admin.b2b.B2bAdminSupport.id;

import com.yuanyuan.b2b.api.ProductTradeAdminApi;
import com.yuanyuan.b2b.api.ProductTradeAdminApi.ProductTradeView;
import com.yuanyuan.b2b.api.ProductTradeAdminApi.SaveProductTradeCommand;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 展示商品的“内部贸易信息”（b2b-#44）：各关联产品的 EXW 底价、交货条件、起订量与规格表原始行。权限 b2b:cost（敏感，预置 B2B 主管）；
 * 只在后台展示，不进快照、AI 知识与 web-b2b。修改走 Idempotency-Key，与审计 b2b:cost-save 同事务（审计不记金额）。
 */
@Tag(name = "admin-b2b-trade")
@RestController
@RequestMapping("/api/admin/v1/b2b/listings/{listingId}/trade")
class B2bProductTradeController {

    private final ProductTradeAdminApi trades;
    private final AdminIdempotency idempotency;
    private final B2bAdminSupport support;

    B2bProductTradeController(ProductTradeAdminApi trades, AdminIdempotency idempotency, B2bAdminSupport support) {
        this.trades = trades;
        this.idempotency = idempotency;
        this.support = support;
    }

    @Operation(operationId = "b2bListingTrade", summary = "展示商品各关联产品的内部贸易信息（底价、交货条件、起订量、规格表原始行）")
    @GetMapping
    @RequirePermission(Permissions.B2B_COST)
    List<B2bProductTrade> list(@PathVariable String listingId) {
        return trades.ofListing(id(listingId)).stream().map(B2bProductTrade::of).toList();
    }

    @Operation(operationId = "b2bSaveProductTrade", summary = "修改某产品的底价、币种、交货条件、起订量（version 为空 = 新建）")
    @PutMapping("/{productId}")
    @RequirePermission(Permissions.B2B_COST)
    List<B2bProductTrade> save(
            @PathVariable String listingId,
            @PathVariable String productId,
            @Valid @RequestBody B2bProductTradeSaveRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long listing = id(listingId);
        long product = id(productId);
        boolean linked = trades.ofListing(listing).stream().anyMatch(t -> t.productId() == product);
        if (!linked) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
        long op = support.operator(http);
        idempotency.run(
                "admin:" + op,
                "b2b.admin.trade.save",
                idempotencyKey,
                Map.of("listingId", listing, "productId", product, "request", req),
                String.class,
                () -> {
                    Map<String, Object> detail = new HashMap<>();
                    detail.put("listingId", listing);
                    detail.put(
                            "priceSet",
                            req.floorPrice() != null && !req.floorPrice().isBlank());
                    support.audited(http, "b2b:cost-save", "b2b_product", r -> product, detail, () -> {
                        trades.save(new SaveProductTradeCommand(
                                product,
                                req.version(),
                                decimal(req.floorPrice()),
                                req.currency(),
                                req.incoterm(),
                                req.moqQty(),
                                op));
                        return product;
                    });
                    return String.valueOf(product);
                });
        return list(listingId);
    }

    private static BigDecimal decimal(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(v.strip());
        } catch (NumberFormatException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
    }

    /** floorPrice 为字符串小数（最多 2 位）；与 currency 要么都填要么都空。 */
    record B2bProductTradeSaveRequest(
            Integer version,

            @Size(max = 24) @Pattern(regexp = "^$|[0-9]{1,16}(\\.[0-9]{1,2})?")
            String floorPrice,

            @Size(max = 3) String currency,
            @Size(max = 8) String incoterm,
            @Min(1) Integer moqQty) {}

    /** 金额以字符串返回；raw 是规格表原始行（表头 → 取值）。 */
    record B2bProductTrade(
            String productId,
            String productTitle,
            String gtin,
            String floorPrice,
            String currency,
            String incoterm,
            Integer moqQty,
            String sourceRef,
            Map<String, String> raw,
            Integer version,
            Instant updatedAt) {
        static B2bProductTrade of(ProductTradeView v) {
            return new B2bProductTrade(
                    String.valueOf(v.productId()),
                    v.productTitle(),
                    v.gtin(),
                    v.floorPrice() == null ? null : v.floorPrice().toPlainString(),
                    v.currency(),
                    v.incoterm(),
                    v.moqQty(),
                    v.sourceRef(),
                    v.raw(),
                    v.version(),
                    v.updatedAt());
        }
    }
}
