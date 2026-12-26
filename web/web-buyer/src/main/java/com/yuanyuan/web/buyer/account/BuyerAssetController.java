package com.yuanyuan.web.buyer.account;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.product.api.ProductBuyerApi;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.user.api.BuyerAssetApi;
import com.yuanyuan.user.api.BuyerAssetApi.FavoriteView;
import com.yuanyuan.user.api.BuyerAssetApi.StockAlertView;
import com.yuanyuan.user.api.BuyerAssetApi.ViewedProduct;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.web.buyer.account.BuyerAssetCards.BuyerAssetCard;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 收藏、最近浏览与到货通知（买家端 #18、#4；切片 U1，变更 iteration-5 #205–#211）。只读写当前买家；写操作按业务键天然幂等（总纲 §11），不另要 Idempotency-Key。
 * 详情页是 ISR，这些状态都由浏览器在登录后单独取。
 */
@Tag(name = "buyer-assets")
@RestController
@RequestMapping("/api/buyer/v1/account")
@BuyerOnly
class BuyerAssetController {

    static final int MAX_PAGE_SIZE = 50;
    static final int RECENT_DEFAULT = 24;
    /** 一次合并请求最多读的条数（服务端再按规则截到 50）。 */
    static final int MAX_MERGE_ITEMS = 200;

    private final BuyerAssetApi assets;
    private final BuyerAssetCards cards;
    private final ProductBuyerApi products;
    private final StockQueryApi stocks;

    BuyerAssetController(BuyerAssetApi assets, BuyerAssetCards cards, ProductBuyerApi products, StockQueryApi stocks) {
        this.assets = assets;
        this.cards = cards;
        this.products = products;
        this.stocks = stocks;
    }

    record FavoriteItem(BuyerAssetCard product, Instant savedAt) {}

    record FavoritePage(List<FavoriteItem> items, long total, int page, int size) {}

    record RecentViewItem(BuyerAssetCard product, Instant viewedAt) {}

    record RecentViewList(List<RecentViewItem> items) {}

    record RecordViewRequest(String productId) {}

    record RecordViewResponse(boolean recorded) {}

    record MergeViewEntry(String productId, Instant viewedAt) {}

    record MergeViewsRequest(List<MergeViewEntry> items) {}

    record MergeViewsResponse(int merged) {}

    record SubscribeStockAlertRequest(String productId, String offerId) {}

    /** @param status WAITING / NOTIFIED / CANCELLED（在邮件里退订了到货通知时） */
    record StockAlertItem(
            String offerId,
            BuyerAssetCard product,
            String status,
            Instant subscribedAt,
            Instant notifiedAt,
            Instant expiresAt) {}

    record StockAlertPage(List<StockAlertItem> items, long total, int page, int size) {}

    record ProductAssetState(boolean favorited, boolean stockAlertWaiting) {}

    // ---------------------------------------------------------------- 详情页按钮状态

    @Operation(operationId = "getProductAssetState", summary = "详情页：当前买家是否已收藏、是否在等到货")
    @GetMapping("/product-asset-state")
    ResponseEntity<ProductAssetState> state(
            @RequestParam long productId, @RequestParam(required = false) Long offerId, HttpServletRequest http) {
        long buyer = buyer(http);
        return noStore(new ProductAssetState(
                assets.favoritedAmong(buyer, List.of(productId)).contains(productId),
                offerId != null && assets.hasWaitingStockAlert(buyer, offerId)));
    }

    // ---------------------------------------------------------------- 收藏

    @Operation(operationId = "listFavorites", summary = "收藏列表（最近收藏的在前，size ≤ 50；失效商品 available = false）")
    @GetMapping("/favorites")
    ResponseEntity<FavoritePage> favorites(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "24") int size,
            HttpServletRequest http) {
        PageResult<FavoriteView> r = assets.listFavorites(buyer(http), pageOf(page, size));
        Map<String, BuyerAssetCard> byId =
                cardMap(r.items().stream().map(FavoriteView::productId).toList(), buyer(http));
        List<FavoriteItem> items = new ArrayList<>();
        for (FavoriteView f : r.items()) {
            BuyerAssetCard c = byId.get(String.valueOf(f.productId()));
            if (c != null) {
                items.add(new FavoriteItem(c, f.createdAt()));
            }
        }
        return noStore(new FavoritePage(items, r.total(), r.page(), r.size()));
    }

    @Operation(operationId = "addFavorite", summary = "收藏（重复收藏无害；最多 1000 件）")
    @PutMapping("/favorites/{productId}")
    void addFavorite(@PathVariable long productId, HttpServletRequest http) {
        requireVisible(productId, buyer(http));
        assets.addFavorite(buyer(http), productId);
    }

    @Operation(operationId = "removeFavorite", summary = "取消收藏（幂等）")
    @DeleteMapping("/favorites/{productId}")
    void removeFavorite(@PathVariable long productId, HttpServletRequest http) {
        assets.removeFavorite(buyer(http), productId);
    }

    // ---------------------------------------------------------------- 最近浏览

    @Operation(operationId = "listRecentViews", summary = "最近浏览（最近的在前，limit ≤ 50）")
    @GetMapping("/recent-views")
    ResponseEntity<RecentViewList> recentViews(@RequestParam(defaultValue = "24") int limit, HttpServletRequest http) {
        List<ViewedProduct> views = assets.recentViews(buyer(http), Math.clamp(limit, 1, MAX_PAGE_SIZE));
        Map<String, BuyerAssetCard> byId =
                cardMap(views.stream().map(ViewedProduct::productId).toList(), buyer(http));
        List<RecentViewItem> items = new ArrayList<>();
        for (ViewedProduct v : views) {
            BuyerAssetCard c = byId.get(String.valueOf(v.productId()));
            if (c != null) {
                items.add(new RecentViewItem(c, v.viewedAt()));
            }
        }
        return noStore(new RecentViewList(items));
    }

    @Operation(operationId = "recordRecentView", summary = "记录一次浏览（拒绝分析类同意时不写，recorded = false）")
    @PostMapping("/recent-views")
    RecordViewResponse recordView(@RequestBody RecordViewRequest req, HttpServletRequest http) {
        return new RecordViewResponse(assets.recordView(buyer(http), id(req == null ? null : req.productId())));
    }

    @Operation(operationId = "mergeRecentViews", summary = "合并游客本地的最近浏览（登录后调用一次）")
    @PostMapping("/recent-views/merge")
    MergeViewsResponse mergeViews(@RequestBody MergeViewsRequest req, HttpServletRequest http) {
        List<MergeViewEntry> entries = req == null || req.items() == null ? List.of() : req.items();
        List<ViewedProduct> views = entries.stream()
                .limit(MAX_MERGE_ITEMS)
                .filter(e -> e != null && e.viewedAt() != null)
                .map(e -> new ViewedProduct(id(e.productId()), e.viewedAt()))
                .toList();
        return new MergeViewsResponse(assets.mergeViews(buyer(http), views));
    }

    @Operation(operationId = "clearRecentViews", summary = "清空最近浏览")
    @DeleteMapping("/recent-views")
    void clearViews(HttpServletRequest http) {
        assets.clearViews(buyer(http));
    }

    // ---------------------------------------------------------------- 到货通知

    @Operation(operationId = "listStockAlerts", summary = "我的到货通知（等待中与已通知，size ≤ 50）")
    @GetMapping("/stock-alerts")
    ResponseEntity<StockAlertPage> stockAlerts(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "24") int size,
            HttpServletRequest http) {
        PageResult<StockAlertView> r = assets.listStockAlerts(buyer(http), pageOf(page, size));
        Map<String, BuyerAssetCard> byId =
                cardMap(r.items().stream().map(StockAlertView::productId).toList(), buyer(http));
        List<StockAlertItem> items = r.items().stream()
                .map(a -> new StockAlertItem(
                        String.valueOf(a.offerId()),
                        byId.get(String.valueOf(a.productId())),
                        a.status().name(),
                        a.subscribedAt(),
                        a.notifiedAt(),
                        a.expiresAt()))
                .filter(i -> i.product() != null)
                .toList();
        return noStore(new StockAlertPage(items, r.total(), r.page(), r.size()));
    }

    @Operation(operationId = "subscribeStockAlert", summary = "订阅到货通知（只接受当前无货的实物商品；重复订阅无害）")
    @PostMapping("/stock-alerts")
    void subscribe(@RequestBody SubscribeStockAlertRequest req, HttpServletRequest http) {
        if (req == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        long productId = id(req.productId());
        long offerId = id(req.offerId());
        requireWatchable(productId, offerId, buyer(http));
        assets.subscribeStockAlert(new BuyerAssetApi.SubscribeStockAlertCommand(
                buyer(http), offerId, productId, http.getRemoteAddr(), http.getHeader("User-Agent")));
    }

    @Operation(operationId = "cancelStockAlert", summary = "取消到货通知（幂等）")
    @DeleteMapping("/stock-alerts/{offerId}")
    void cancel(@PathVariable long offerId, HttpServletRequest http) {
        assets.cancelStockAlert(buyer(http), offerId);
    }

    /** 能收藏的前提：商品存在且未封禁（已下架、停产的仍可收藏，列表标灰）。 */
    private void requireVisible(long productId, long userId) {
        boolean visible = products.batchGetCards(List.of(productId)).stream()
                .anyMatch(c -> c.status() == ProductStatus.ACTIVE || c.status() == ProductStatus.RETIRED);
        if (!visible || cards.hidden(productId, userId)) {
            throw new BizException(ProductError.PRODUCT_NOT_FOUND);
        }
    }

    /**
     * 只有实物、在售、当前无货才能订阅：到货信号是库存 StockChanged，虚拟商品没有（凭证池补货不发），停产的不会再到货；
     * 已经有货的等不到下一次“无货 → 有货”。
     */
    private void requireWatchable(long productId, long offerId, long userId) {
        ProductBuyerApi.ProductDetailView d = products.getProductDetail(productId);
        boolean physicalOnSale = d.status() == ProductStatus.ACTIVE
                && d.offers().stream()
                        .anyMatch(o -> o.offerId() == offerId && o.fulfillmentType() == FulfillmentType.PHYSICAL);
        boolean inStock =
                stocks.batchGetStock(List.of(offerId)).stream().anyMatch(StockQueryApi.OfferStockView::inStock);
        if (!physicalOnSale || inStock || cards.hidden(productId, userId)) {
            throw new BizException(UserError.USER_STOCK_ALERT_NOT_AVAILABLE);
        }
    }

    private Map<String, BuyerAssetCard> cardMap(List<Long> productIds, long userId) {
        return cards.cards(productIds, userId).stream()
                .collect(Collectors.toMap(BuyerAssetCard::productId, Function.identity(), (a, b) -> a));
    }

    private static PageQuery pageOf(int page, int size) {
        return new PageQuery(page, Math.min(size, MAX_PAGE_SIZE));
    }

    private static long buyer(HttpServletRequest http) {
        return Auth.buyer(http).accountId();
    }

    private static long id(String raw) {
        try {
            long v = raw == null ? 0 : Long.parseLong(raw.trim());
            if (v <= 0) {
                throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
            }
            return v;
        } catch (NumberFormatException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
