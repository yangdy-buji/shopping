package com.yuanyuan.product.application.offer;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.events.product.OfferChangeType;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.product.api.BatchResult;
import com.yuanyuan.product.api.ContentReviewStatus;
import com.yuanyuan.product.api.ItemCondition;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.ReturnPolicy;
import com.yuanyuan.product.api.SaleMode;
import com.yuanyuan.product.api.ShelfBlocker;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.domain.listing.ListingCatalog;
import com.yuanyuan.product.domain.offer.OfferRules;
import com.yuanyuan.product.domain.offer.OfferShelfPolicy;
import com.yuanyuan.product.infrastructure.catalog.CategoryMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductRow;
import com.yuanyuan.product.infrastructure.catalog.ProductSubmissionMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductSubmissionRow;
import com.yuanyuan.product.infrastructure.offer.OfferMapper;
import com.yuanyuan.product.infrastructure.offer.OfferRow;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

/**
 * offer 上下架、封禁与自动上架（publish_intent）。上架前置条件一律经 {@link OfferShelfPolicy} 判定：
 * 编辑页展示、手动上架、审核通过后与监听价格 / 库存事件的自动上架共用同一份事实与判定。
 */
@Service
public class OfferShelfService {

    private static final Logger log = LoggerFactory.getLogger(OfferShelfService.class);

    private final SellerFulfillmentApi fulfillment;

    static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    /** 批量上下架、封禁、解封一次最多处理的 offer 数：整批在一个事务里，过大会形成长事务。 */
    static final int MAX_BATCH = 200;

    private final OfferMapper offers;
    private final ProductMapper products;
    private final ProductSubmissionMapper submissions;
    private final PriceQueryApi prices;
    private final StockQueryApi stock;
    private final ProductSupport support;
    private final com.yuanyuan.spi.runtime.ext.ExtensionExecutor extensions;
    /** 价内含税站点的税率判定（cn-#37）；单测不注入时不判定。 */
    private InclusiveTaxShelfCheck taxCheck;
    /** 生鲜类目判定（cn-#145）；单测不注入时按不是生鲜。 */
    private CategoryMapper categories;

    OfferShelfService(
            OfferMapper offers,
            ProductMapper products,
            ProductSubmissionMapper submissions,
            PriceQueryApi prices,
            StockQueryApi stock,
            SellerFulfillmentApi fulfillment,
            ProductSupport support,
            com.yuanyuan.spi.runtime.ext.ExtensionExecutor extensions) {
        this.extensions = extensions;
        this.fulfillment = fulfillment;
        this.offers = offers;
        this.products = products;
        this.submissions = submissions;
        this.prices = prices;
        this.stock = stock;
        this.support = support;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setTaxCheck(InclusiveTaxShelfCheck taxCheck) {
        this.taxCheck = taxCheck;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setCategories(CategoryMapper categories) {
        this.categories = categories;
    }

    private Set<Long> perishableCategories(Collection<ProductRow> products) {
        List<Long> ids = products.stream()
                .map(p -> p.categoryId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        return categories == null || ids.isEmpty()
                ? Set.of()
                : categories.selectByIds(ids).stream()
                        .filter(c -> ListingCatalog.PERISHABLE.equals(c.restrictedType))
                        .map(c -> c.id)
                        .collect(Collectors.toSet());
    }

    // ---------- 判定 ----------

    /** 批量取判定所需的事实：产品、有效价格（PriceQueryApi）、实物库存可售（StockQueryApi）。 */
    public Map<Long, List<ShelfBlocker>> blockers(Collection<OfferRow> rows) {
        if (rows.isEmpty()) {
            return Map.of();
        }
        List<Long> bound =
                rows.stream().filter(o -> o.productId != null).map(o -> o.id).toList();
        Map<Long, ProductRow> productById = productsOf(rows);
        Set<Long> perishable = perishableCategories(productById.values());
        Map<Long, Boolean> priced = bound.isEmpty() ? Map.of() : prices.hasEffectivePrice(bound, support.instant());
        List<Long> physical = rows.stream()
                .filter(o -> o.productId != null && o.fulfillmentType == FulfillmentType.PHYSICAL)
                .map(o -> o.id)
                .toList();
        Map<Long, Boolean> inStock = physical.isEmpty()
                ? Map.of()
                : stock.batchGetStock(physical).stream()
                        .collect(Collectors.toMap(
                                StockQueryApi.OfferStockView::offerId,
                                StockQueryApi.OfferStockView::inStock,
                                (a, b) -> a));
        Map<Long, List<SellerFulfillmentApi.FreightTemplateDto>> templates = new LinkedHashMap<>();
        Map<Long, List<ShelfBlocker>> out = new LinkedHashMap<>();
        InclusiveTaxShelfCheck.Batch tax = taxCheck == null ? null : taxCheck.batch();
        for (OfferRow o : rows) {
            ProductRow p = o.productId == null ? null : productById.get(o.productId);
            Boolean freight = o.fulfillmentType == FulfillmentType.PHYSICAL ? freightAvailable(o, templates) : null;
            out.put(
                    o.id,
                    OfferShelfPolicy.evaluate(
                            extensions,
                            com.yuanyuan.config.api.BizIdentityApi.forExtensions(
                                    null, o.sellerId == null ? 0L : o.sellerId, o.fulfillmentType),
                            facts(
                                    o,
                                    p,
                                    Boolean.TRUE.equals(priced.get(o.id)),
                                    inStock.get(o.id),
                                    freight,
                                    tax == null ? null : tax.configured(p),
                                    p != null && perishable.contains(p.categoryId))));
        }
        return out;
    }

    /**
     * 实物 offer 是否有可用运费模板（iteration-4 #337，与计价 FreightTemplates 解析同口径）：offer 指定的模板启用且配送方一致，
     * 或卖家该配送方有启用的默认模板（指定模板停用 / 不存在时计价也回落到默认模板）。按卖家只查一次；查询失败返回 null（不阻断）。
     */
    private Boolean freightAvailable(OfferRow o, Map<Long, List<SellerFulfillmentApi.FreightTemplateDto>> cache) {
        List<SellerFulfillmentApi.FreightTemplateDto> list;
        try {
            list = cache.computeIfAbsent(o.sellerId, fulfillment::listFreightTemplates);
        } catch (RuntimeException e) {
            log.warn("freight templates unavailable for seller {}: {}", o.sellerId, e.toString());
            return null;
        }
        DeliveryBy by = DeliveryBy.fromModes(support.readDeliveryModes(o.deliveryModes));
        return availableTemplate(list, o.freightTemplateId, by);
    }

    static boolean availableTemplate(
            List<SellerFulfillmentApi.FreightTemplateDto> list, Long templateId, DeliveryBy by) {
        for (SellerFulfillmentApi.FreightTemplateDto t : list) {
            boolean active = "ACTIVE".equals(t.status());
            boolean sameBy = DeliveryBy.orPlatform(t.deliveryBy()) == by;
            if (active && sameBy && (t.isDefault() || (templateId != null && templateId.equals(t.id())))) {
                return true;
            }
        }
        return false;
    }

    public List<ShelfBlocker> blockers(OfferRow row) {
        return blockers(List.of(row)).get(row.id);
    }

    private OfferShelfPolicy.Facts facts(
            OfferRow o,
            ProductRow p,
            boolean priced,
            Boolean inStock,
            Boolean freight,
            Boolean taxRate,
            boolean perishable) {
        boolean physical = o.fulfillmentType == FulfillmentType.PHYSICAL;
        return new OfferShelfPolicy.Facts(
                OfferStatus.valueOf(o.status),
                p == null ? null : ProductStatus.valueOf(p.status),
                ContentReviewStatus.valueOf(o.contentReviewStatus),
                p != null && priced,
                physical ? (inStock == null ? Boolean.FALSE : inStock) : null,
                o.fulfillmentType,
                SaleMode.valueOf(o.saleMode),
                ItemCondition.valueOf(o.itemCondition),
                support.read(o.returnPolicy, ReturnPolicy.class),
                support.readDeliveryModes(o.deliveryModes),
                support.read(o.fulfillmentConfig, MAP),
                o.handlingDays,
                p == null ? null : p.weightLb,
                o.capFlags == null ? 0 : o.capFlags,
                freight,
                taxRate,
                perishable);
    }

    private Map<Long, ProductRow> productsOf(Collection<OfferRow> rows) {
        List<Long> ids = rows.stream()
                .map(o -> o.productId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        return ids.isEmpty()
                ? Map.of()
                : products.selectByIds(ids).stream().collect(Collectors.toMap(p -> p.id, Function.identity()));
    }

    // ---------- 上下架 ----------

    @Transactional
    public BatchResult onShelf(long sellerId, List<Long> offerIds) {
        requireBatchSize(offerIds);
        List<Long> ok = new ArrayList<>();
        Map<Long, String> failed = new LinkedHashMap<>();
        Map<Long, OfferRow> rows = mine(sellerId, offerIds);
        Map<Long, List<ShelfBlocker>> blockers = blockers(rows.values());
        for (Long id : offerIds) {
            OfferRow o = rows.get(id);
            if (o == null) {
                failed.put(id, ProductError.PRODUCT_OFFER_NOT_FOUND.name());
                continue;
            }
            if (OfferStatus.ON_SHELF.name().equals(o.status)) {
                ok.add(id);
                continue;
            }
            List<ShelfBlocker> b = blockers.get(id);
            if (!b.isEmpty()) {
                failed.put(id, b.stream().map(ShelfBlocker::code).distinct().collect(Collectors.joining(",")));
                continue;
            }
            if (applied(id, failed, () -> putOnShelf(o))) {
                ok.add(id);
            }
        }
        return new BatchResult(ok, failed);
    }

    /** 前置条件满足则上架并返回 true（调用方已判定或此处重新判定）。 */
    @Transactional
    public boolean tryOnShelf(OfferRow o) {
        if (OfferStatus.ON_SHELF.name().equals(o.status) || !blockers(o).isEmpty()) {
            return false;
        }
        putOnShelf(o);
        return true;
    }

    private void putOnShelf(OfferRow o) {
        OfferRules.requireCanOnShelf(OfferStatus.valueOf(o.status));
        LocalDateTime now = support.now();
        // 上架后清除 publish_intent：之后手动下架不会被事件再次自动上架
        // first_on_shelf_at 只在首次上架时写入（搜索新品排序）；on_shelf_at 为最近一次上架时间
        boolean first = o.firstOnShelfAt == null;
        update(
                o,
                w -> w.set("status", OfferStatus.ON_SHELF.name())
                        .set("on_shelf_at", now)
                        .set(first, "first_on_shelf_at", now)
                        .set("publish_intent", false)
                        .set("off_shelf_reason", null));
        o.status = OfferStatus.ON_SHELF.name();
        o.onShelfAt = now;
        if (first) {
            o.firstOnShelfAt = now;
        }
        o.publishIntent = false;
        o.offShelfReason = null;
        emit(o, OfferChangeType.ON_SHELF, Set.of());
    }

    /** publish_intent 为真且前置条件满足时自动上架（价格、库存事件，内容审核通过，产品审核通过后调用）。 */
    @Transactional
    public boolean tryAutoPublish(long offerId) {
        OfferRow o = offers.selectById(offerId);
        if (o == null || o.deleted() || !Boolean.TRUE.equals(o.publishIntent)) {
            return false;
        }
        String s = o.status;
        if (OfferStatus.BANNED.name().equals(s) || OfferStatus.ON_SHELF.name().equals(s)) {
            return false;
        }
        return tryOnShelf(o);
    }

    @Transactional
    public BatchResult offShelf(long sellerId, List<Long> offerIds, String reason) {
        requireBatchSize(offerIds);
        List<Long> ok = new ArrayList<>();
        Map<Long, String> failed = new LinkedHashMap<>();
        Map<Long, OfferRow> rows = mine(sellerId, offerIds);
        for (Long id : offerIds) {
            OfferRow o = rows.get(id);
            if (o == null) {
                failed.put(id, ProductError.PRODUCT_OFFER_NOT_FOUND.name());
            } else if (!OfferStatus.ON_SHELF.name().equals(o.status)) {
                failed.put(id, ProductError.PRODUCT_ILLEGAL_STATE.name());
            } else if (applied(id, failed, () -> takeOff(o))) {
                ok.add(id);
            }
        }
        return new BatchResult(ok, failed);
    }

    /** 巡检驳回：内容审核置 REJECTED（改完重新过审才能上架），在售的同时下架（变更 iteration-5 #371）。 */
    public void rejectForCompliance(OfferRow o, String note) {
        update(
                o,
                w -> w.set("content_review_status", ContentReviewStatus.REJECTED.name())
                        .set("content_review_note", note)
                        .set("publish_intent", false));
        o.contentReviewStatus = ContentReviewStatus.REJECTED.name();
        o.publishIntent = false;
        emit(o, OfferChangeType.EDITED, Set.of("contentReviewStatus"));
        if (OfferStatus.ON_SHELF.name().equals(o.status)) {
            takeOff(o);
        }
    }

    private void takeOff(OfferRow o) {
        OfferRules.requireCanOffShelf(OfferStatus.valueOf(o.status));
        update(o, w -> w.set("status", OfferStatus.OFF_SHELF.name()).set("publish_intent", false));
        o.status = OfferStatus.OFF_SHELF.name();
        emit(o, OfferChangeType.OFF_SHELF, Set.of());
    }

    /**
     * 系统下架并记原因码（平台 SPI S10：供应商下架 SUPPLIER_DELISTED、成本暂停 SUPPLIER_COST_PAUSED）：只下架在售的，清 publish_intent（之后不会被
     * 价格、库存事件自动上架）；恢复由运营沿 {@link #onShelf} 重新上架（前置条件照旧判定），上架时清空原因码。
     *
     * @return 本次是否下架
     */
    @Transactional
    public boolean offShelfBySystem(long offerId, String reasonCode) {
        OfferRow o = offers.selectById(offerId);
        if (o == null || !OfferStatus.ON_SHELF.name().equals(o.status)) {
            return false;
        }
        OfferRules.requireCanOffShelf(OfferStatus.valueOf(o.status));
        update(
                o,
                w -> w.set("status", OfferStatus.OFF_SHELF.name())
                        .set("publish_intent", false)
                        .set("off_shelf_reason", reasonCode));
        o.status = OfferStatus.OFF_SHELF.name();
        o.publishIntent = false;
        o.offShelfReason = reasonCode;
        emit(o, OfferChangeType.OFF_SHELF, Set.of());
        return true;
    }

    /** 产品停产：在售 offer 自动下架。 */
    @Transactional
    public void offShelfAllOfProduct(long productId, String reason) {
        for (OfferRow o : offers.selectList(
                new QueryWrapper<OfferRow>().eq("product_id", productId).eq("status", OfferStatus.ON_SHELF.name()))) {
            takeOff(o);
        }
        offers.update(
                null, new UpdateWrapper<OfferRow>().eq("product_id", productId).set("publish_intent", false));
    }

    /** 产品封禁：全部 offer 强制封禁并锁定。 */
    @Transactional
    public void banAllOfProduct(long productId, String reason, long operatorId) {
        for (OfferRow o : offers.selectList(
                new QueryWrapper<OfferRow>().eq("product_id", productId).ne("status", OfferStatus.BANNED.name()))) {
            doBan(o, reason);
        }
    }

    @Transactional
    public BatchResult ban(List<Long> offerIds, String reason) {
        ProductSupport.require(
                !ProductSupport.blank(reason),
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.reasonRequired"));
        requireBatchSize(offerIds);
        List<Long> ok = new ArrayList<>();
        Map<Long, String> failed = new LinkedHashMap<>();
        for (Long id : offerIds) {
            OfferRow o = offers.selectById(id);
            if (o == null) {
                failed.put(id, ProductError.PRODUCT_OFFER_NOT_FOUND.name());
            } else if (OfferStatus.BANNED.name().equals(o.status)) {
                failed.put(id, ProductError.PRODUCT_ILLEGAL_STATE.name());
            } else if (applied(id, failed, () -> doBan(o, reason))) {
                ok.add(id);
            }
        }
        return new BatchResult(ok, failed);
    }

    private void doBan(OfferRow o, String reason) {
        OfferRules.requireCanBan(OfferStatus.valueOf(o.status));
        String r = reason.length() > 255 ? reason.substring(0, 255) : reason;
        update(
                o,
                w -> w.set("status", OfferStatus.BANNED.name())
                        .set("ban_reason", r)
                        .set("publish_intent", false));
        o.status = OfferStatus.BANNED.name();
        o.banReason = r;
        emit(o, OfferChangeType.BANNED, Set.of());
    }

    /** 解封：BANNED → OFF_SHELF；所属产品仍为 BLOCKED 的不能解封。 */
    @Transactional
    public BatchResult unban(List<Long> offerIds) {
        requireBatchSize(offerIds);
        List<Long> ok = new ArrayList<>();
        Map<Long, String> failed = new LinkedHashMap<>();
        for (Long id : offerIds) {
            OfferRow o = offers.selectById(id);
            if (o == null) {
                failed.put(id, ProductError.PRODUCT_OFFER_NOT_FOUND.name());
                continue;
            }
            if (!OfferStatus.BANNED.name().equals(o.status)) {
                failed.put(id, ProductError.PRODUCT_ILLEGAL_STATE.name());
                continue;
            }
            ProductRow p = o.productId == null ? null : products.selectById(o.productId);
            if (p != null && ProductStatus.BLOCKED.name().equals(p.status)) {
                failed.put(id, "PRODUCT_BLOCKED");
                continue;
            }
            OfferRules.requireCanUnban(OfferStatus.BANNED);
            boolean done = applied(id, failed, () -> {
                update(o, w -> w.set("status", OfferStatus.OFF_SHELF.name()).set("ban_reason", null));
                o.status = OfferStatus.OFF_SHELF.name();
                emit(o, OfferChangeType.UNBANNED, Set.of());
            });
            if (done) {
                ok.add(id);
            }
        }
        return new BatchResult(ok, failed);
    }

    // ---------- 审核联动 ----------

    /** 内容审核：PENDING → APPROVED / REJECTED；通过后按 publish_intent 自动上架。 */
    @Transactional
    public void reviewContent(long offerId, boolean approve, String note) {
        OfferRow o = offers.selectById(offerId);
        if (o == null || o.deleted()) {
            throw new BizException(ProductError.PRODUCT_OFFER_NOT_FOUND);
        }
        if (!ContentReviewStatus.PENDING.name().equals(o.contentReviewStatus)) {
            throw new BizException(ProductError.PRODUCT_ILLEGAL_STATE);
        }
        ContentReviewStatus to = approve ? ContentReviewStatus.APPROVED : ContentReviewStatus.REJECTED;
        update(o, w -> w.set("content_review_status", to.name()).set("content_review_note", note));
        o.contentReviewStatus = to.name();
        emit(o, OfferChangeType.EDITED, Set.of("contentReviewStatus"));
        if (approve) {
            tryAutoPublish(o.id);
        }
    }

    /**
     * 新产品审核通过：与审核同一事务回填 product_id、family_id，内容审核置 APPROVED，发 OfferChanged(PRODUCT_BOUND)；
     * publish_intent 且前置条件满足时随即上架（此时通常还没有价格与库存，由之后的价格 / 库存事件触发）。
     *
     * @param targets 关联该提交的 offer → 要绑定的变体（表单发品全部为第一个变体；发品协议按 sellerSku 对应各自的变体）
     * @return 实际绑定的 offer（已绑定过产品的跳过）
     */
    @Transactional
    public List<Long> bindApprovedProducts(Map<Long, ProductRow> targets) {
        List<Long> bound = new ArrayList<>();
        for (Map.Entry<Long, ProductRow> e : targets.entrySet()) {
            OfferRow o = offers.selectById(e.getKey());
            if (o == null || o.productId != null) {
                continue;
            }
            bind(o, e.getValue(), ContentReviewStatus.APPROVED, false);
            bound.add(o.id);
        }
        bound.forEach(this::tryAutoPublish);
        return bound;
    }

    /**
     * 待审核产品的 offer 草稿改为绑定已有产品（发品协议：此前版本未命中、本版命中产品库）。内容审核按快速通道规则给出。
     * 只处理未绑定产品的 offer；发 PRODUCT_BOUND。
     */
    @Transactional
    public void bindExistingProduct(long offerId, ProductRow product, ContentReviewStatus review) {
        OfferRow o = offers.selectById(offerId);
        if (o == null || o.productId != null) {
            throw new BizException(
                    ProductError.PRODUCT_ILLEGAL_STATE,
                    MessageText.variant(ProductError.PRODUCT_ILLEGAL_STATE, "offerAlreadyBound"));
        }
        bind(o, product, review, true);
    }

    /** @param detach 同时解除与旧产品提交的关联（改绑已有产品时；审核通过的绑定保留关联，提交详情据此列出 offer） */
    private void bind(OfferRow o, ProductRow p, ContentReviewStatus review, boolean detach) {
        update(o, w -> {
            w.set("product_id", p.id).set("family_id", p.familyId).set("content_review_status", review.name());
            if (detach) {
                w.set("submission_id", null);
                o.submissionId = null;
            }
        });
        o.productId = p.id;
        o.familyId = p.familyId;
        o.contentReviewStatus = review.name();
        emit(o, OfferChangeType.PRODUCT_BOUND, Set.of("productId"));
    }

    /**
     * 未绑定产品的 offer 草稿改挂到新的待审核产品提交（发品协议：上一版被驳回或撤回后提交了新版本，沿用同一 sellerSku 的草稿）。
     * 新提交须属于同一商家、NEW_PRODUCT 且 PENDING；内容审核回到 PENDING。
     */
    @Transactional
    public void relinkSubmission(long offerId, long submissionId) {
        OfferRow o = offers.selectById(offerId);
        ProductSubmissionRow s = submissions.selectById(submissionId);
        if (o == null || s == null || !s.sellerId.equals(o.sellerId)) {
            throw new BizException(ProductError.PRODUCT_SUBMISSION_NOT_FOUND);
        }
        if (o.productId != null || !"NEW_PRODUCT".equals(s.submissionType) || !"PENDING".equals(s.status)) {
            throw new BizException(
                    ProductError.PRODUCT_ILLEGAL_STATE,
                    MessageText.variant(ProductError.PRODUCT_ILLEGAL_STATE, "offerSubmissionMismatch"));
        }
        if (Long.valueOf(submissionId).equals(o.submissionId)) {
            return;
        }
        update(
                o,
                w -> w.set("submission_id", submissionId)
                        .set("content_review_status", ContentReviewStatus.PENDING.name()));
        o.submissionId = submissionId;
        o.contentReviewStatus = ContentReviewStatus.PENDING.name();
        emit(o, OfferChangeType.EDITED, Set.of("submissionId"));
    }

    // ---------- 公共 ----------

    static void requireBatchSize(List<Long> offerIds) {
        ProductSupport.require(
                offerIds.size() <= MAX_BATCH,
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.batchTooLarge", MAX_BATCH));
    }

    /**
     * 批量操作里执行一个 offer 的状态变更：该 offer 被并发改过（自动上架监听、标签物化、巡检）时只把它记入 failed，其余照常处理，
     * 不让一行版本冲突回滚整批。
     *
     * <p>前提：{@code change} 的第一步就是 {@link #update} 的条件更新，冲突时影响 0 行、此前没有任何写入，所以在同一事务里跳过它是安全的；
     * 往这些变更里加“条件更新之前的写入”会破坏这个前提。
     */
    static boolean applied(Long id, Map<Long, String> failed, Runnable change) {
        try {
            change.run();
            return true;
        } catch (BizException e) {
            if (!ProductError.PRODUCT_VERSION_CONFLICT.name().equals(e.code())) {
                throw e;
            }
            failed.put(id, ProductError.PRODUCT_VERSION_CONFLICT.name());
            return false;
        }
    }

    /** 条件更新（WHERE id + version），影响 0 行即版本冲突；成功后 o.version 自增。 */
    void update(OfferRow o, Consumer<UpdateWrapper<OfferRow>> sets) {
        UpdateWrapper<OfferRow> w = new UpdateWrapper<OfferRow>().eq("id", o.id).eq("version", o.version);
        sets.accept(w);
        LocalDateTime now = support.now();
        w.set("version", o.version + 1).set("updated_at", now);
        if (offers.update(null, w) == 0) {
            throw new BizException(ProductError.PRODUCT_VERSION_CONFLICT);
        }
        o.version = o.version + 1;
        o.updatedAt = now;
    }

    void emit(OfferRow o, OfferChangeType type, Set<String> changedFields) {
        support.offerChanged(
                o.id,
                o.productId,
                o.sellerId,
                type,
                productTypeOf(o),
                o.fulfillmentType,
                Boolean.TRUE.equals(o.giftOnly),
                changedFields,
                o.version);
    }

    /** 产品类型：已绑定取产品，待审核取提交草稿的第一个变体。 */
    String productTypeOf(OfferRow o) {
        if (o.productId != null) {
            ProductRow p = products.selectById(o.productId);
            return p == null ? null : p.productType;
        }
        if (o.submissionId != null) {
            ProductSubmissionRow s = submissions.selectById(o.submissionId);
            if (s != null) {
                Map<String, Object> payload = support.read(s.payload, MAP);
                Object variants = payload == null ? null : payload.get("variants");
                if (variants instanceof List<?> l
                        && !l.isEmpty()
                        && l.getFirst() instanceof Map<?, ?> m
                        && m.get("type") != null) {
                    return String.valueOf(m.get("type"));
                }
            }
        }
        return null;
    }

    Map<Long, OfferRow> mine(long sellerId, List<Long> offerIds) {
        if (offerIds == null || offerIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, OfferRow> out = new HashMap<>();
        for (OfferRow o : offers.selectByIds(offerIds)) {
            if (o.sellerId == sellerId && !o.deleted()) {
                out.put(o.id, o);
            }
        }
        return out;
    }
}
