package com.yuanyuan.web.seller;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.inventory.api.StockManageApi;
import com.yuanyuan.inventory.api.StockManageApi.AdjustmentCommand;
import com.yuanyuan.inventory.api.StockManageApi.AdjustmentLine;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.inventory.api.StockQueryApi.OfferStockView;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.inventory.api.WarehouseAdminApi.WarehouseView;
import com.yuanyuan.merchant.api.SellerAccountApi.StaffSession;
import com.yuanyuan.merchant.api.SellerPermissions;
import com.yuanyuan.product.api.BatchResult;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.CatalogAdminApi.OfferListItemView;
import com.yuanyuan.product.api.CatalogAdminApi.OfferQuery;
import com.yuanyuan.product.api.ChangeRequestStatus;
import com.yuanyuan.product.api.ChangeSource;
import com.yuanyuan.product.api.ContentReviewStatus;
import com.yuanyuan.product.api.GuardrailHit;
import com.yuanyuan.product.api.OfferSellerApi;
import com.yuanyuan.product.api.OfferSellerApi.OfferEditView;
import com.yuanyuan.product.api.OfferSellerApi.SaveOfferCommand;
import com.yuanyuan.product.api.OfferSellerApi.SaveOfferResult;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.PriceQueryApi.EffectivePriceQuery;
import com.yuanyuan.product.api.PriceQueryApi.EffectivePriceView;
import com.yuanyuan.product.api.PriceQueryApi.OfferQty;
import com.yuanyuan.product.api.PriceSellerApi;
import com.yuanyuan.product.api.PriceSellerApi.ChangePriceCommand;
import com.yuanyuan.product.api.PriceSellerApi.PriceItem;
import com.yuanyuan.product.api.PriceSellerApi.PriceItemResult;
import com.yuanyuan.product.api.PriceType;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.ReturnPolicy;
import com.yuanyuan.product.api.ShelfBlocker;
import com.yuanyuan.web.seller.SellerOffers.SellerOfferTermsJson;
import com.yuanyuan.web.seller.SellerTexts.SellerBatchJson;
import com.yuanyuan.web.seller.SellerTexts.SellerOfferIssueJson;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 商家自己的报价：编辑、改价、改库存、上下架（变更 iteration-5 #1066）。 */
@Tag(name = "seller-offer")
@RestController
@RequestMapping("/api/seller/v1/offers")
@RequirePermission(SellerPermissions.PRODUCT)
class SellerOfferController {

    private static final BigDecimal MAX_STOCK = new BigDecimal("999999");

    private final OfferSellerApi offers;
    private final CatalogAdminApi catalog;
    private final SellerCategories categories;
    private final PriceSellerApi prices;
    private final PriceQueryApi effective;
    private final StockQueryApi stocks;
    private final StockManageApi stockManage;
    private final WarehouseAdminApi warehouses;
    private final SellerOffers terms;
    private final SellerPaymentGate payment;
    private final SellerTexts texts;
    private final SellerAudit audit;
    private final TransactionTemplate tx;
    private final Clock clock;

    SellerOfferController(
            OfferSellerApi offers,
            CatalogAdminApi catalog,
            SellerCategories categories,
            PriceSellerApi prices,
            PriceQueryApi effective,
            StockQueryApi stocks,
            StockManageApi stockManage,
            WarehouseAdminApi warehouses,
            SellerOffers terms,
            SellerPaymentGate payment,
            SellerTexts texts,
            SellerAudit audit,
            TransactionTemplate tx,
            Clock clock) {
        this.offers = offers;
        this.catalog = catalog;
        this.categories = categories;
        this.prices = prices;
        this.effective = effective;
        this.stocks = stocks;
        this.stockManage = stockManage;
        this.warehouses = warehouses;
        this.terms = terms;
        this.payment = payment;
        this.texts = texts;
        this.audit = audit;
        this.tx = tx;
        this.clock = clock;
    }

    /**
     * @param available 可售数
     * @param reserved 已下单、还没发走的数量
     */
    record SellerStockJson(String available, String reserved) {
        static SellerStockJson of(OfferStockView v) {
            if (v == null) {
                return null;
            }
            BigDecimal reserved = v.byWarehouse().stream()
                    .map(w -> w.locked().add(w.committed()))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            return new SellerStockJson(plain(v.totalAvailable()), plain(reserved));
        }
    }

    record SellerOfferRowJson(
            String offerId,
            String productId,
            String submissionId,
            String sellerSku,
            String title,
            String mainImage,
            OfferStatus status,
            ContentReviewStatus reviewStatus,
            String reviewNote,
            String banReason,
            SellerMoneyJson price,
            SellerStockJson stock,
            Instant updatedAt) {}

    record SellerOfferDetailJson(
            String offerId,
            String productId,
            String submissionId,
            String sellerSku,
            String title,
            String mainImage,
            List<String> variants,
            ProductStatus productStatus,
            OfferStatus status,
            ContentReviewStatus reviewStatus,
            String reviewNote,
            String banReason,
            SellerOfferTermsJson terms,
            SellerMoneyJson price,
            SellerStockJson stock,
            List<SellerOfferIssueJson> blockers,
            int version) {}

    @Operation(operationId = "sellerOfferList", summary = "自己的商品列表，含当前售价与库存")
    @GetMapping
    PageResult<SellerOfferRowJson> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest http) {
        long sellerId = SellerSessions.current(http).sellerId();
        PageResult<OfferListItemView> r = offers.listOffers(
                sellerId,
                new OfferQuery(
                        SellerArguments.optionalEnum(OfferStatus.class, status), null, null, null, keyword, sellerId),
                new PageQuery(page, size));
        List<Long> ids = r.items().stream().map(OfferListItemView::offerId).toList();
        Map<Long, SellerMoneyJson> price = prices(ids);
        Map<Long, OfferStockView> stock = stock(ids);
        return r.map(o -> new SellerOfferRowJson(
                String.valueOf(o.offerId()),
                text(o.productId()),
                text(o.submissionId()),
                o.sellerSku(),
                o.title(),
                o.mainImage(),
                o.status(),
                o.contentReviewStatus(),
                o.contentReviewNote(),
                o.banReason(),
                price.get(o.offerId()),
                SellerStockJson.of(stock.get(o.offerId())),
                o.updatedAt()));
    }

    @Operation(operationId = "sellerOfferDetail", summary = "商品详情；blockers 为还差什么才能上架")
    @GetMapping("/{offerId}")
    SellerOfferDetailJson detail(@PathVariable String offerId, HttpServletRequest http) {
        return detail(SellerSessions.current(http).sellerId(), SellerArguments.id(offerId));
    }

    private SellerOfferDetailJson detail(long sellerId, long id) {
        OfferEditView o = offers.getOfferForEdit(sellerId, id);
        CatalogAdminApi.ProductSummaryView p = o.product();
        ReturnPolicy rp = o.returnPolicy();
        return new SellerOfferDetailJson(
                String.valueOf(o.offerId()),
                text(o.productId()),
                text(o.submissionId()),
                o.sellerSku(),
                p == null ? null : p.title(),
                p == null ? null : p.mainImage(),
                p == null || p.variantAttrs() == null
                        ? List.of()
                        : p.variantAttrs().stream().map(a -> a.value()).toList(),
                p == null ? null : p.status(),
                o.status(),
                o.contentReviewStatus(),
                o.contentReviewNote(),
                o.banReason(),
                new SellerOfferTermsJson(
                        o.handlingDays(),
                        rp == null ? null : rp.returnable(),
                        rp == null ? null : rp.returnDays(),
                        rp == null ? null : rp.buyerPaysReturnShipping(),
                        rp == null ? null : rp.exemptReason(),
                        rp == null ? null : rp.qualityHours()),
                prices(List.of(id)).get(id),
                SellerStockJson.of(stock(List.of(id)).get(id)),
                texts.blockers(blockers(sellerId, o)),
                o.version());
    }

    private List<ShelfBlocker> blockers(long sellerId, OfferEditView o) {
        // 产品审核通过前，售价、库存、重量都还不能设置，只告诉商家在等审核
        if (o.productId() == null) {
            List<ShelfBlocker> pending = o.blockers().stream()
                    .filter(b -> "PRODUCT_PENDING_REVIEW".equals(b.code()))
                    .toList();
            return pending.isEmpty() ? o.blockers() : pending;
        }
        if (o.status() == OfferStatus.ON_SHELF || payment.ready(sellerId)) {
            return o.blockers();
        }
        return Stream.concat(
                        o.blockers().stream(),
                        Stream.of(new ShelfBlocker(
                                SellerPaymentGate.CODE,
                                null,
                                "Set up WeChat Pay before putting products on sale.",
                                ShelfBlocker.KEY_PREFIX + SellerPaymentGate.CODE)))
                .toList();
    }

    /** @param productId 产品库里的产品（来自匹配结果） */
    record SellerOfferCreateRequest(String productId, String sellerSku, SellerOfferTermsJson terms) {}

    record SellerOfferUpdateRequest(String sellerSku, SellerOfferTermsJson terms, Integer version) {}

    record SellerOfferSaveJson(String offerId, int version, List<SellerOfferIssueJson> issues) {}

    @Operation(operationId = "sellerOfferCreate", summary = "对产品库里已有的产品建自己的报价（草稿）")
    @PostMapping
    SellerOfferSaveJson create(
            @RequestBody SellerOfferCreateRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        StaffSession me = SellerSessions.current(http);
        long productId = SellerArguments.id(req.productId());
        categories.require(catalog.getProduct(productId).categoryId());
        WarehouseView w = SellerShippingController.requireWarehouse(warehouses, me.sellerId());
        return save(
                me,
                terms.command(
                        SellerArguments.requestId(me.sellerId(), key),
                        null,
                        null,
                        productId,
                        null,
                        req.sellerSku(),
                        req.terms(),
                        w,
                        null),
                "merchant:offer:create",
                http);
    }

    @Operation(operationId = "sellerOfferUpdate", summary = "改商家货号、备货天数与退货政策；只影响之后的订单")
    @PutMapping("/{offerId}")
    SellerOfferSaveJson update(
            @PathVariable String offerId, @RequestBody SellerOfferUpdateRequest req, HttpServletRequest http) {
        StaffSession me = SellerSessions.current(http);
        if (req.version() == null) {
            throw SellerArguments.invalid();
        }
        long id = SellerArguments.id(offerId);
        WarehouseView w = SellerShippingController.requireWarehouse(warehouses, me.sellerId());
        ReturnPolicy current = offers.getOfferForEdit(me.sellerId(), id).returnPolicy();
        return save(
                me,
                terms.command(null, id, req.version(), null, null, req.sellerSku(), req.terms(), w, current),
                "merchant:offer:update",
                http);
    }

    private SellerOfferSaveJson save(StaffSession me, SaveOfferCommand cmd, String action, HttpServletRequest http) {
        SaveOfferResult r = tx.execute(st -> {
            SaveOfferResult saved = offers.saveOffer(me.sellerId(), cmd);
            audit.record(http, action, "OFFER", String.valueOf(saved.offerId()), Map.of());
            return saved;
        });
        return new SellerOfferSaveJson(String.valueOf(r.offerId()), r.version(), texts.issues(r.issues()));
    }

    // ---------------------------------------------------------------- 价格与库存

    /** @param confirm 涨跌幅触发提醒后，带同一个 Idempotency-Key 再提交一次表示确认 */
    record SellerPriceRequest(SellerMoneyJson price, Boolean confirm) {}

    /** @param status APPLIED 已生效；NEED_CONFIRM 要再确认；PENDING_APPROVAL 平台审批中；REJECTED 被拦下 */
    record SellerPriceResultJson(ChangeRequestStatus status, List<GuardrailHit> hits) {}

    @Operation(operationId = "sellerOfferPrice", summary = "改日常售价；须带 Idempotency-Key")
    @PutMapping("/{offerId}/price")
    SellerPriceResultJson price(
            @PathVariable String offerId,
            @RequestBody SellerPriceRequest req,
            @RequestHeader("Idempotency-Key") String key,
            HttpServletRequest http) {
        StaffSession me = SellerSessions.current(http);
        long id = SellerArguments.id(offerId);
        String requestId = SellerArguments.requestId(me.sellerId(), key);
        var amount = SellerMoneyJson.toMoney(req.price());
        if (amount == null || amount.amount().signum() <= 0) {
            throw SellerArguments.invalid();
        }
        PriceItemResult r = tx.execute(st -> {
            PriceItemResult item = prices.changePrices(
                            me.sellerId(),
                            new ChangePriceCommand(
                                    requestId,
                                    ChangeSource.FORM,
                                    null,
                                    List.of(new PriceItem(id, PriceType.REGULAR, amount, null, null)),
                                    me.staffId()))
                    .items()
                    .getFirst();
            if (item.status() == ChangeRequestStatus.NEED_CONFIRM && Boolean.TRUE.equals(req.confirm())) {
                item = prices.confirmChanges(me.sellerId(), requestId, me.staffId())
                        .items()
                        .getFirst();
            }
            audit.record(
                    http,
                    "merchant:offer:price",
                    "OFFER",
                    String.valueOf(id),
                    Map.of(
                            "price",
                            amount.amount().toPlainString(),
                            "status",
                            item.status().name()));
            return item;
        });
        return new SellerPriceResultJson(r.status(), r.hits() == null ? List.of() : r.hits());
    }

    /** @param onHand 仓里实际有多少件，含已下单、还没发走的 */
    record SellerStockRequest(String onHand) {}

    @Operation(operationId = "sellerOfferStock", summary = "按实际在库数量改库存；可售数 = 在库 − 已下单未发走")
    @PutMapping("/{offerId}/stock")
    SellerStockJson stock(
            @PathVariable String offerId,
            @RequestBody SellerStockRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        StaffSession me = SellerSessions.current(http);
        long id = SellerArguments.id(offerId);
        BigDecimal onHand = SellerArguments.decimal(req.onHand());
        if (onHand.signum() < 0
                || onHand.compareTo(MAX_STOCK) > 0
                || onHand.stripTrailingZeros().scale() > 0) {
            throw SellerArguments.invalid();
        }
        offers.getOfferForEdit(me.sellerId(), id);
        WarehouseView w = SellerShippingController.requireWarehouse(warehouses, me.sellerId());
        tx.executeWithoutResult(st -> {
            String no = stockManage.submitAdjustment(new AdjustmentCommand(
                    SellerArguments.requestId(me.sellerId(), key),
                    me.sellerId(),
                    w.id(),
                    "STOCKTAKE",
                    List.of(new AdjustmentLine(id, onHand, null)),
                    null,
                    null,
                    null,
                    null,
                    me.staffId()));
            stockManage.confirmAdjustment(me.sellerId(), no, me.staffId());
            audit.record(http, "merchant:offer:stock", "OFFER", String.valueOf(id), Map.of("onHand", plain(onHand)));
        });
        return SellerStockJson.of(stock(List.of(id)).get(id));
    }

    // ---------------------------------------------------------------- 上下架

    record SellerOfferIdsRequest(List<String> offerIds) {}

    @Operation(operationId = "sellerOfferOnShelf", summary = "批量上架；没满足条件的在 failed 里说明原因")
    @PostMapping("/on-shelf")
    SellerBatchJson onShelf(@RequestBody SellerOfferIdsRequest req, HttpServletRequest http) {
        return batch(
                http,
                req,
                "merchant:offer:on-shelf",
                (me, ids) -> payment.ready(me.sellerId())
                        ? offers.onShelf(me.sellerId(), ids)
                        : new BatchResult(
                                List.of(),
                                ids.stream()
                                        .distinct()
                                        .collect(Collectors.toMap(Function.identity(), id -> SellerPaymentGate.CODE))));
    }

    @Operation(operationId = "sellerOfferOffShelf", summary = "批量下架；已有订单照常履约")
    @PostMapping("/off-shelf")
    SellerBatchJson offShelf(@RequestBody SellerOfferIdsRequest req, HttpServletRequest http) {
        return batch(
                http,
                req,
                "merchant:offer:off-shelf",
                (me, ids) -> offers.offShelf(me.sellerId(), ids, "seller off shelf"));
    }

    @Operation(operationId = "sellerOfferDelete", summary = "批量删除没在售的报价")
    @PostMapping("/delete")
    SellerBatchJson delete(@RequestBody SellerOfferIdsRequest req, HttpServletRequest http) {
        return batch(
                http, req, "merchant:offer:delete", (me, ids) -> offers.deleteOffers(me.sellerId(), ids, me.staffId()));
    }

    private interface BatchAction {
        BatchResult run(StaffSession me, List<Long> ids);
    }

    private SellerBatchJson batch(HttpServletRequest http, SellerOfferIdsRequest req, String action, BatchAction run) {
        StaffSession me = SellerSessions.current(http);
        List<Long> ids = SellerArguments.ids(req.offerIds());
        return texts.batch(tx.execute(st -> {
            BatchResult r = run.run(me, ids);
            r.succeeded().forEach(id -> audit.record(http, action, "OFFER", String.valueOf(id), Map.of()));
            return r;
        }));
    }

    // ----------------------------------------------------------------

    private Map<Long, SellerMoneyJson> prices(List<Long> ids) {
        return ids.isEmpty()
                ? Map.of()
                : effective
                        .getEffectivePrices(new EffectivePriceQuery(
                                ids.stream()
                                        .map(id -> new OfferQty(id, Quantity.ONE))
                                        .toList(),
                                clock.instant(),
                                null,
                                null,
                                true))
                        .stream()
                        .collect(Collectors.toMap(
                                EffectivePriceView::offerId, v -> SellerMoneyJson.of(v.regularPrice())));
    }

    private Map<Long, OfferStockView> stock(List<Long> ids) {
        return ids.isEmpty()
                ? Map.of()
                : stocks.batchGetStock(ids).stream()
                        .collect(Collectors.toMap(OfferStockView::offerId, Function.identity()));
    }

    static String plain(BigDecimal v) {
        return v == null ? null : v.stripTrailingZeros().toPlainString();
    }

    private static String text(Long id) {
        return id == null ? null : String.valueOf(id);
    }
}
