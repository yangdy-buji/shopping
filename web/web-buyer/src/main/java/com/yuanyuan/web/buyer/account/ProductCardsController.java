package com.yuanyuan.web.buyer.account;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.web.buyer.account.BuyerAssetCards.BuyerAssetCard;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 按 id 取商品卡片（公开）：游客的最近浏览只在浏览器本地，首页楼层用它取卡片（切片 U1，变更 iteration-5 #207）。
 * 路径在 /catalog 下：GET 不下发 XSRF Cookie。不缓存：id 组合因人而异，共享缓存命中率低。
 */
@Tag(name = "buyer-catalog")
@RestController
@PublicEndpoint
class ProductCardsController {

    static final int MAX_IDS = 50;

    private final BuyerAssetCards cards;

    ProductCardsController(BuyerAssetCards cards) {
        this.cards = cards;
    }

    record ProductCardList(List<BuyerAssetCard> items) {}

    @Operation(operationId = "listProductCards", summary = "按 id 取商品卡片（最多 50 个，顺序与入参一致，不存在的不返回）")
    @GetMapping("/api/buyer/v1/catalog/product-cards")
    ResponseEntity<ProductCardList> list(@RequestParam String productIds, HttpServletRequest http) {
        List<Long> ids;
        try {
            ids = Arrays.stream(productIds.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .map(Long::parseLong)
                    .distinct()
                    .toList();
        } catch (NumberFormatException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        if (ids.size() > MAX_IDS) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        Long viewer = Auth.current(http)
                .filter(SessionPrincipal::isBuyer)
                .map(SessionPrincipal::accountId)
                .orElse(null);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new ProductCardList(cards.cards(ids, viewer).stream()
                        .filter(c -> c.url() != null) // 封禁的商品对游客等同不存在（详情页 410）
                        .toList()));
    }
}
