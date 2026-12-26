package com.yuanyuan.web.buyer.product;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.product.api.ProductError;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商品详情（公开接口，游客可用；买家端页面 /p/{familySlug}-{familyId}?v={productId}）。
 *
 * <p>状态码（商品领域页“URL 与 SEO”）：ACTIVE 200；RETIRED 200（availability = DISCONTINUED）；全部 offer 下架 200
 * （OUT_OF_STOCK）；BLOCKED 410（PRODUCT_GONE）；款不存在 404（PRODUCT_FAMILY_NOT_FOUND）。
 *
 * <p>缓存：响应含按请求时刻计算的价格与可售，{@code Cache-Control: no-cache}——中间缓存每次都须回源，运营改价、上下架下一次请求即生效
 * （价格模块也不做本地缓存，见设计变更 #34）。路由判定接口同样 no-cache（slug 变更、封禁需即时反映）。
 */
@Tag(name = "buyer-product")
@RestController
@RequestMapping("/api/buyer/v1/product-families")
@PublicEndpoint
class ProductPageController {

    static final CacheControl NO_CACHE = CacheControl.noCache();

    private final ProductPageAssembler assembler;

    ProductPageController(ProductPageAssembler assembler) {
        this.assembler = assembler;
    }

    @Operation(summary = "商品详情：产品 + offers + 有效价 + 可售 + 店铺名 + 同款变体；v 为空或不属于该款时取默认变体")
    @GetMapping("/{familyId}")
    ResponseEntity<ProductPageView> detail(
            @PathVariable String familyId, @RequestParam(required = false) String v, HttpServletRequest http) {
        return ResponseEntity.ok().cacheControl(NO_CACHE).body(assembler.page(id(familyId), variant(v), viewer(http)));
    }

    @Operation(summary = "详情页路由判定（slug、变体参数、状态），不含价格与库存；供买家端 301 / 410 / 404 判定")
    @GetMapping("/{familyId}/route")
    ResponseEntity<ProductPageView.Route> route(
            @PathVariable String familyId, @RequestParam(required = false) String v, HttpServletRequest http) {
        return ResponseEntity.ok().cacheControl(NO_CACHE).body(assembler.route(id(familyId), variant(v), viewer(http)));
    }

    /** 登录买家的 id；未登录为空。只用来判断限定受众的商品能不能看。 */
    private static Long viewer(HttpServletRequest http) {
        return Auth.current(http)
                .filter(SessionPrincipal::isBuyer)
                .map(SessionPrincipal::accountId)
                .orElse(null);
    }

    static long id(String familyId) {
        try {
            return Long.parseLong(familyId);
        } catch (NumberFormatException e) {
            throw new BizException(ProductError.PRODUCT_FAMILY_NOT_FOUND);
        }
    }

    /** 非数字的变体参数按未指定处理（买家端随后 301 到规范地址）。 */
    static Long variant(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
