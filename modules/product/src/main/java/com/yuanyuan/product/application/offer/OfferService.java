package com.yuanyuan.product.application.offer;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.events.product.OfferChangeType;
import com.yuanyuan.product.api.BatchResult;
import com.yuanyuan.product.api.CatalogAdminApi.OfferListItemView;
import com.yuanyuan.product.api.CatalogAdminApi.OfferQuery;
import com.yuanyuan.product.api.CatalogAdminApi.ProductSummaryView;
import com.yuanyuan.product.api.ContentReviewStatus;
import com.yuanyuan.product.api.CreatedVia;
import com.yuanyuan.product.api.ItemCondition;
import com.yuanyuan.product.api.OfferSellerApi;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.ProductType;
import com.yuanyuan.product.api.ReturnPolicy;
import com.yuanyuan.product.api.SaleMode;
import com.yuanyuan.product.api.ShelfBlocker;
import com.yuanyuan.product.api.SubmissionStatus;
import com.yuanyuan.product.api.SubmissionType;
import com.yuanyuan.product.api.ValidationIssue;
import com.yuanyuan.product.api.VariantAttr;
import com.yuanyuan.product.api.WarrantyView;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.application.catalog.CategoryService;
import com.yuanyuan.product.domain.offer.OfferShelfPolicy;
import com.yuanyuan.product.infrastructure.catalog.CategoryMapper;
import com.yuanyuan.product.infrastructure.catalog.CategoryRow;
import com.yuanyuan.product.infrastructure.catalog.ProductMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductRow;
import com.yuanyuan.product.infrastructure.catalog.ProductSubmissionMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductSubmissionRow;
import com.yuanyuan.product.infrastructure.offer.OfferMapper;
import com.yuanyuan.product.infrastructure.offer.OfferRow;
import com.yuanyuan.product.infrastructure.offer.OfferServiceMapper;
import com.yuanyuan.product.infrastructure.offer.OfferServiceRow;
import com.yuanyuan.product.infrastructure.offer.WarrantyTermsMapper;
import com.yuanyuan.product.infrastructure.offer.WarrantyTermsRow;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

/** 商家商品：保存（新建 / 编辑、快速通道）、上下架、保修条款、列表与编辑页。 */
@Service
class OfferService implements OfferSellerApi {

    private static final TypeReference<List<VariantAttr>> VARIANTS = new TypeReference<>() {};
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    private final OfferMapper offers;
    private final ProductMapper products;
    private final CategoryMapper categories;
    private final ProductSubmissionMapper submissions;
    private final WarrantyTermsMapper warranties;
    private final OfferShelfService shelf;
    private final EntityTagService entityTags;
    private final BrandAuthorizationService brandAuth;
    private final CategoryService templates;
    private final ProductSupport support;
    private final OfferServiceMapper offerServices;

    OfferService(
            OfferMapper offers,
            ProductMapper products,
            CategoryMapper categories,
            ProductSubmissionMapper submissions,
            WarrantyTermsMapper warranties,
            OfferShelfService shelf,
            EntityTagService entityTags,
            BrandAuthorizationService brandAuth,
            CategoryService templates,
            ProductSupport support,
            OfferServiceMapper offerServices) {
        this.offerServices = offerServices;
        this.offers = offers;
        this.products = products;
        this.categories = categories;
        this.submissions = submissions;
        this.warranties = warranties;
        this.shelf = shelf;
        this.entityTags = entityTags;
        this.brandAuth = brandAuth;
        this.templates = templates;
        this.support = support;
    }

    @Override
    public CategoryTemplateView getCategoryTemplate(long categoryId) {
        return templates.getCategoryTemplate(categoryId);
    }

    // ---------- 保存 ----------

    @Override
    @Transactional
    public SaveOfferResult saveOffer(long sellerId, SaveOfferCommand cmd) {
        boolean[] onShelf = {false};
        long id = support.idempotent(cmd.requestId(), "SAVE_OFFER", () -> {
            OfferRow o = cmd.offerId() == null ? create(sellerId, cmd) : edit(sellerId, cmd);
            if (cmd.publishNow() && o.productId != null) {
                onShelf[0] = shelf.tryOnShelf(o);
            } else if (Boolean.TRUE.equals(o.publishIntent)) {
                onShelf[0] = shelf.tryAutoPublish(o.id);
            }
            return o.id;
        });
        OfferRow o = offers.selectById(id);
        List<ValidationIssue> issues = new ArrayList<>();
        if (!OfferStatus.ON_SHELF.name().equals(o.status) && (cmd.publishNow() || cmd.publishIntent())) {
            for (ShelfBlocker b : shelf.blockers(o)) {
                issues.add(new ValidationIssue(b.field(), b.code(), b.message(), b.messageKey(), b.args()));
            }
        }
        return new SaveOfferResult(
                o.id,
                o.version,
                issues,
                onShelf[0] || OfferStatus.ON_SHELF.name().equals(o.status));
    }

    private OfferRow create(long sellerId, SaveOfferCommand cmd) {
        ProductRow product = null;
        ProductSubmissionRow submission = null;
        if (cmd.productId() != null) {
            ProductSupport.require(
                    cmd.submissionId() == null,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.productOrSubmission"));
            product = products.selectById(cmd.productId());
            if (product == null) {
                throw new BizException(ProductError.PRODUCT_NOT_FOUND);
            }
            if (!ProductStatus.ACTIVE.name().equals(product.status)) {
                // 停产与封禁的产品不能新建 offer
                throw new BizException(
                        ProductError.PRODUCT_ILLEGAL_STATE,
                        MessageText.variant(ProductError.PRODUCT_ILLEGAL_STATE, "offerNeedsActiveProduct"));
            }
        } else {
            ProductSupport.require(
                    cmd.submissionId() != null,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.productRequired"));
            submission = submissions.selectById(cmd.submissionId());
            if (submission == null || submission.sellerId != sellerId) {
                throw new BizException(ProductError.PRODUCT_SUBMISSION_NOT_FOUND);
            }
            if (!SubmissionType.NEW_PRODUCT.name().equals(submission.submissionType)
                    || !SubmissionStatus.PENDING.name().equals(submission.status)) {
                throw new BizException(
                        ProductError.PRODUCT_ILLEGAL_STATE,
                        MessageText.variant(ProductError.PRODUCT_ILLEGAL_STATE, "submissionNotPending"));
            }
        }
        LocalDateTime now = support.now();
        OfferRow o = new OfferRow();
        o.id = support.nextId();
        o.sellerId = sellerId;
        o.shopId = sellerId == 1L ? 1L : sellerId; // 一期自营：seller 1 / shop 1；二期按商家店铺（offer 已带 shop_id）
        o.productId = product == null ? null : product.id;
        o.familyId = product == null ? null : product.familyId;
        o.submissionId = submission == null ? null : submission.id;
        o.pricingUnitMode = "UNIT";
        o.measureUnit = "EA";
        o.status = OfferStatus.DRAFT.name();
        o.capFlags = 0L;
        o.createdVia = (cmd.createdVia() == null ? CreatedVia.FORM : cmd.createdVia()).name();
        o.contentReviewStatus = product == null
                ? ContentReviewStatus.PENDING.name()
                : brandAuth.initialReview(sellerId, product).name();
        o.version = 0;
        o.createdAt = now;
        apply(o, sellerId, cmd, product);
        o.updatedAt = now;
        try {
            offers.insert(o);
        } catch (DuplicateKeyException e) {
            throw duplicate(e);
        }
        shelf.emit(o, OfferChangeType.CREATED, Set.of());
        return o;
    }

    private OfferRow edit(long sellerId, SaveOfferCommand cmd) {
        OfferRow o = offers.selectById(cmd.offerId());
        if (o == null || o.sellerId != sellerId) {
            throw new BizException(ProductError.PRODUCT_OFFER_NOT_FOUND);
        }
        if (cmd.version() != null && cmd.version() != o.version.intValue()) {
            throw new BizException(ProductError.PRODUCT_VERSION_CONFLICT);
        }
        if (cmd.productId() != null && !cmd.productId().equals(o.productId)) {
            throw new BizException(
                    ProductError.PRODUCT_ILLEGAL_STATE,
                    MessageText.variant(ProductError.PRODUCT_ILLEGAL_STATE, "offerProductImmutable"));
        }
        ProductRow product = o.productId == null ? null : products.selectById(o.productId);
        OfferRow before = copy(o);
        apply(o, sellerId, cmd, product);
        Set<String> changed = changedFields(before, o);
        try {
            shelf.update(
                    o,
                    w -> w.set("seller_sku", o.sellerSku)
                            .set("item_condition", o.itemCondition)
                            .set("sale_mode", o.saleMode)
                            .set("fulfillment_type", o.fulfillmentType)
                            .set("fulfillment_config", o.fulfillmentConfig)
                            .set("delivery_modes", o.deliveryModes)
                            .set("freight_template_id", o.freightTemplateId)
                            .set("handling_days", o.handlingDays)
                            .set("warranty_terms_id", o.warrantyTermsId)
                            .set("return_policy", o.returnPolicy)
                            .set("gift_only", o.giftOnly)
                            .set("title_suffix", o.titleSuffix)
                            .set("publish_intent", o.publishIntent));
        } catch (DuplicateKeyException e) {
            throw duplicate(e);
        }
        if (!changed.isEmpty()) {
            shelf.emit(o, OfferChangeType.EDITED, changed);
        }
        return o;
    }

    /** 校验并写入可编辑字段（交易配置即时生效，只影响之后的订单）。 */
    private void apply(OfferRow o, long sellerId, SaveOfferCommand cmd, ProductRow product) {
        ProductSupport.require(
                !ProductSupport.blank(cmd.sellerSku()) && cmd.sellerSku().trim().length() <= 64,
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.sellerSkuRequired"));
        ProductSupport.require(
                cmd.fulfillmentType() != null,
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.fulfillmentTypeRequired"));
        ItemCondition condition = cmd.condition() == null ? ItemCondition.NEW : cmd.condition();
        SaleMode saleMode = cmd.saleMode() == null ? SaleMode.IN_STOCK : cmd.saleMode();
        if (condition != ItemCondition.NEW || saleMode != SaleMode.IN_STOCK) {
            // 成色 REFURBISHED / USED、订阅与两种预售模式二期上线
            throw new BizException(ProductError.PRODUCT_NOT_SUPPORTED_YET);
        }
        if (!OfferShelfPolicy.PHASE1_FULFILLMENT.contains(cmd.fulfillmentType())) {
            throw new BizException(
                    ProductError.PRODUCT_NOT_SUPPORTED_YET,
                    MessageText.variant(ProductError.PRODUCT_NOT_SUPPORTED_YET, "fulfillmentType"));
        }
        if (product != null
                && (ProductType.GOODS.name().equals(product.productType)
                                != (cmd.fulfillmentType() == FulfillmentType.PHYSICAL)
                        || ProductType.SERVICE.name().equals(product.productType)
                                != (cmd.fulfillmentType() == FulfillmentType.SERVICE_APPOINTMENT))) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.fulfillmentTypeMismatch"));
        }
        if (cmd.deliveryModes() != null) {
            ProductSupport.require(
                    cmd.deliveryModes().stream().allMatch(Objects::nonNull),
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.deliveryModes"));
        }
        if (cmd.warrantyTermsId() != null) {
            WarrantyTermsRow w = warranties.selectById(cmd.warrantyTermsId());
            if (w == null || w.sellerId != sellerId) {
                throw new BizException(ProductError.PRODUCT_WARRANTY_NOT_FOUND);
            }
        }
        ReturnPolicy rp = cmd.returnPolicy();
        if (rp == null && product != null) {
            CategoryRow c = categories.selectById(product.categoryId);
            rp = c == null ? null : support.read(c.defaultReturnPolicy, ReturnPolicy.class);
        }
        ProductSupport.require(
                rp != null, MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.returnPolicyRequired"));
        if (cmd.handlingDays() != null) {
            ProductSupport.require(
                    cmd.handlingDays() >= 0 && cmd.handlingDays() <= 30,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.handlingDaysRange"));
        }
        o.sellerSku = cmd.sellerSku().trim();
        o.itemCondition = condition.name();
        o.saleMode = saleMode.name();
        o.fulfillmentType = cmd.fulfillmentType();
        o.fulfillmentConfig = support.write(cmd.fulfillmentConfig());
        o.deliveryModes = cmd.deliveryModes() == null || cmd.deliveryModes().isEmpty()
                ? null
                : support.write(cmd.deliveryModes());
        o.freightTemplateId = cmd.freightTemplateId();
        o.handlingDays = cmd.handlingDays();
        o.warrantyTermsId = cmd.warrantyTermsId();
        o.returnPolicy = support.write(rp);
        o.giftOnly = cmd.giftOnly();
        o.titleSuffix = cmd.titleSuffix();
        o.publishIntent = cmd.publishIntent();
    }

    private static BizException duplicate(DuplicateKeyException e) {
        return String.valueOf(e.getMessage()).contains("uk_seller_sku")
                ? new BizException(ProductError.PRODUCT_OFFER_SKU_TAKEN)
                : new BizException(ProductError.PRODUCT_OFFER_DUPLICATED);
    }

    private static OfferRow copy(OfferRow o) {
        OfferRow c = new OfferRow();
        c.sellerSku = o.sellerSku;
        c.fulfillmentType = o.fulfillmentType;
        c.fulfillmentConfig = o.fulfillmentConfig;
        c.deliveryModes = o.deliveryModes;
        c.freightTemplateId = o.freightTemplateId;
        c.handlingDays = o.handlingDays;
        c.warrantyTermsId = o.warrantyTermsId;
        c.returnPolicy = o.returnPolicy;
        c.giftOnly = o.giftOnly;
        c.titleSuffix = o.titleSuffix;
        c.publishIntent = o.publishIntent;
        return c;
    }

    /** EDITED 事件的字段路径（listing-agent 据此标记人工确认的字段）。 */
    private Set<String> changedFields(OfferRow a, OfferRow b) {
        Set<String> out = new LinkedHashSet<>();
        diff(out, "sellerSku", a.sellerSku, b.sellerSku);
        diff(out, "fulfillmentType", a.fulfillmentType, b.fulfillmentType);
        diff(out, "fulfillmentConfig", a.fulfillmentConfig, b.fulfillmentConfig);
        diff(out, "deliveryModes", a.deliveryModes, b.deliveryModes);
        diff(out, "freightTemplateId", a.freightTemplateId, b.freightTemplateId);
        diff(out, "handlingDays", a.handlingDays, b.handlingDays);
        diff(out, "warrantyTermsId", a.warrantyTermsId, b.warrantyTermsId);
        diff(out, "giftOnly", a.giftOnly, b.giftOnly);
        diff(out, "titleSuffix", a.titleSuffix, b.titleSuffix);
        diff(out, "publishIntent", a.publishIntent, b.publishIntent);
        ReturnPolicy ra = support.read(a.returnPolicy, ReturnPolicy.class);
        ReturnPolicy rb = support.read(b.returnPolicy, ReturnPolicy.class);
        if (ra != null && rb != null) {
            diff(out, "returnPolicy.returnable", ra.returnable(), rb.returnable());
            diff(out, "returnPolicy.returnDays", ra.returnDays(), rb.returnDays());
            diff(
                    out,
                    "returnPolicy.buyerPaysReturnShipping",
                    ra.buyerPaysReturnShipping(),
                    rb.buyerPaysReturnShipping());
            diff(out, "returnPolicy.policyVersion", ra.policyVersion(), rb.policyVersion());
        }
        return out;
    }

    private static void diff(Set<String> out, String field, Object a, Object b) {
        if (!Objects.equals(a, b)) {
            out.add(field);
        }
    }

    // ---------- 上下架 ----------

    @Override
    public BatchResult onShelf(long sellerId, List<Long> offerIds) {
        return shelf.onShelf(sellerId, offerIds);
    }

    @Override
    public BatchResult offShelf(long sellerId, List<Long> offerIds, String reason) {
        return shelf.offShelf(sellerId, offerIds, reason);
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public int updateCapabilities(long sellerId, UpdateCapabilitiesCommand cmd) {
        return entityTags.updateCapabilities(sellerId, cmd);
    }

    // ---------- 保修条款 ----------

    @Override
    @Transactional
    public long saveWarrantyTerms(long sellerId, SaveWarrantyTermsCommand cmd) {
        ProductSupport.require(
                !ProductSupport.blank(cmd.name()) && !ProductSupport.blank(cmd.coverage()) && cmd.durationDays() > 0,
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.warrantyRequired"));
        LocalDateTime now = support.now();
        WarrantyTermsRow w;
        if (cmd.termsId() == null) {
            w = new WarrantyTermsRow();
            w.id = support.nextId();
            w.sellerId = sellerId;
            w.version = 1;
            w.createdAt = now;
        } else {
            w = warranties.selectById(cmd.termsId());
            if (w == null || w.sellerId != sellerId) {
                throw new BizException(ProductError.PRODUCT_WARRANTY_NOT_FOUND);
            }
            // 条款文本变化即新版本（订单快照引用版本号）
            if (!w.coverage.equals(cmd.coverage()) || w.durationDays != cmd.durationDays()) {
                w.version = w.version + 1;
            }
        }
        w.name = cmd.name().trim();
        w.durationDays = cmd.durationDays();
        w.coverage = cmd.coverage();
        w.status = cmd.enabled() ? "ACTIVE" : "DISABLED";
        w.updatedAt = now;
        if (cmd.termsId() == null) {
            warranties.insert(w);
        } else {
            warranties.updateById(w);
        }
        return w.id;
    }

    @Override
    public List<WarrantyView> listWarrantyTerms(long sellerId) {
        return warranties
                .selectList(new QueryWrapper<WarrantyTermsRow>()
                        .eq("seller_id", sellerId)
                        .orderByDesc("id"))
                .stream()
                .map(OfferService::warrantyView)
                .toList();
    }

    static WarrantyView warrantyView(WarrantyTermsRow w) {
        return new WarrantyView(w.id, w.name, w.durationDays, w.coverage, w.version);
    }

    // ---------- 品牌授权 ----------

    @Override
    public long submitBrandAuthorization(long sellerId, SubmitBrandAuthorizationCommand cmd) {
        return brandAuth.submit(sellerId, cmd);
    }

    // ---------- 查询 ----------

    @Override
    public PageResult<OfferListItemView> listOffers(long sellerId, OfferQuery query, PageQuery page) {
        OfferQuery q = new OfferQuery(
                query.status(),
                query.contentReviewStatus(),
                query.productId(),
                query.categoryId(),
                query.keyword(),
                sellerId,
                query.tagCode());
        return search(q, page);
    }

    PageResult<OfferListItemView> search(OfferQuery q, PageQuery page) {
        QueryWrapper<OfferRow> w = new QueryWrapper<OfferRow>()
                .eq(q.sellerId() != null, "seller_id", q.sellerId())
                .eq(
                        q.status() != null,
                        "status",
                        q.status() == null ? null : q.status().name())
                .eq(
                        q.contentReviewStatus() != null,
                        "content_review_status",
                        q.contentReviewStatus() == null
                                ? null
                                : q.contentReviewStatus().name())
                .eq(q.productId() != null, "product_id", q.productId());
        if (q.categoryId() != null) {
            w.inSql(
                    "product_id",
                    "SELECT id FROM product WHERE category_id = "
                            + q.categoryId().longValue());
        }
        if (!ProductSupport.blank(q.tagCode())) {
            // 按标签筛选（变更 iteration-5 #483）：offer 标或产品标命中；被 no_search 的商品不进索引，所以查实例表不走搜索
            w.apply(
                    "(id IN (SELECT entity_id FROM entity_tag WHERE entity_type = 'OFFER' AND tag_code = {0})"
                            + " OR product_id IN (SELECT entity_id FROM entity_tag WHERE entity_type = 'PRODUCT' AND tag_code = {0}))",
                    q.tagCode().trim());
        }
        if (!ProductSupport.blank(q.keyword())) {
            String k = q.keyword().trim();
            List<Long> byTitle =
                    products
                            .selectList(new QueryWrapper<ProductRow>()
                                    .select("id")
                                    .like("title", k)
                                    .last("LIMIT 500"))
                            .stream()
                            .map(p -> p.id)
                            .toList();
            w.and(x -> {
                x.like("seller_sku", k);
                if (!byTitle.isEmpty()) {
                    x.or().in("product_id", byTitle);
                }
            });
        }
        long total = offers.selectCount(w);
        List<OfferRow> rows = offers.selectList(
                w.orderByDesc("updated_at").last("LIMIT " + page.size() + " OFFSET " + page.offset()));
        return PageResult.of(items(rows), total, page);
    }

    private List<OfferListItemView> items(List<OfferRow> rows) {
        Map<Long, ProductRow> ps = productsOf(rows);
        Map<Long, String> pendingTitles = pendingTitles(rows);
        return rows.stream()
                .map(o -> {
                    ProductRow p = o.productId == null ? null : ps.get(o.productId);
                    return new OfferListItemView(
                            o.id,
                            o.sellerId,
                            o.productId,
                            o.submissionId,
                            o.sellerSku,
                            p == null ? pendingTitles.get(o.id) : p.title,
                            p == null ? null : p.mainImage,
                            OfferStatus.valueOf(o.status),
                            ContentReviewStatus.valueOf(o.contentReviewStatus),
                            o.contentReviewNote,
                            Boolean.TRUE.equals(o.publishIntent),
                            Boolean.TRUE.equals(o.giftOnly),
                            o.fulfillmentType,
                            o.banReason,
                            ProductSupport.instant(o.onShelfAt),
                            ProductSupport.instant(o.updatedAt),
                            o.version);
                })
                .toList();
    }

    private Map<Long, ProductRow> productsOf(List<OfferRow> rows) {
        List<Long> ids = rows.stream()
                .map(o -> o.productId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        return ids.isEmpty()
                ? Map.of()
                : products.selectByIds(ids).stream().collect(Collectors.toMap(p -> p.id, Function.identity()));
    }

    /** 待审核 offer 的标题取提交草稿的款名。 */
    private Map<Long, String> pendingTitles(List<OfferRow> rows) {
        Map<Long, String> out = new java.util.HashMap<>();
        for (OfferRow o : rows) {
            if (o.productId == null && o.submissionId != null) {
                ProductSubmissionRow s = submissions.selectById(o.submissionId);
                Map<String, Object> payload = s == null ? null : support.read(s.payload, MAP);
                if (payload != null && payload.get("familyName") != null) {
                    out.put(o.id, String.valueOf(payload.get("familyName")));
                }
            }
        }
        return out;
    }

    @Override
    public OfferEditView getOfferForEdit(long sellerId, long offerId) {
        OfferRow o = offers.selectById(offerId);
        if (o == null || o.sellerId != sellerId) {
            throw new BizException(ProductError.PRODUCT_OFFER_NOT_FOUND);
        }
        return editView(o);
    }

    OfferEditView editView(OfferRow o) {
        ProductRow p = o.productId == null ? null : products.selectById(o.productId);
        ProductSummaryView summary = p == null
                ? null
                : new ProductSummaryView(
                        p.id,
                        p.familyId,
                        p.categoryId,
                        p.title,
                        p.gtin,
                        p.brandId,
                        p.modelNumber,
                        p.mainImage,
                        support.readList(p.variantAttrs, VARIANTS),
                        ProductType.valueOf(p.productType),
                        ProductStatus.valueOf(p.status),
                        p.version);
        return new OfferEditView(
                o.id,
                o.sellerId,
                o.shopId,
                o.productId,
                o.familyId,
                o.submissionId,
                o.sellerSku,
                ItemCondition.valueOf(o.itemCondition),
                SaleMode.valueOf(o.saleMode),
                o.fulfillmentType,
                support.read(o.fulfillmentConfig, MAP),
                o.deliveryModes == null ? List.of() : support.readDeliveryModes(o.deliveryModes),
                o.freightTemplateId,
                o.handlingDays,
                o.warrantyTermsId,
                support.read(o.returnPolicy, ReturnPolicy.class),
                Boolean.TRUE.equals(o.giftOnly),
                o.titleSuffix,
                OfferStatus.valueOf(o.status),
                o.banReason,
                ContentReviewStatus.valueOf(o.contentReviewStatus),
                o.contentReviewNote,
                Boolean.TRUE.equals(o.publishIntent),
                CreatedVia.valueOf(o.createdVia),
                ProductSupport.instant(o.onShelfAt),
                o.version,
                summary,
                shelf.blockers(o),
                com.yuanyuan.product.domain.offer.CapFlags.has(
                        o.capFlags == null ? 0L : o.capFlags,
                        com.yuanyuan.product.domain.offer.CapFlags.NOT_SEARCHABLE),
                com.yuanyuan.product.domain.offer.CapFlags.priceHidden(o.capFlags == null ? 0L : o.capFlags));
    }

    // ---------------------------------------------------------------- 搭配服务（迭代 6 切片 6A）

    @Override
    @Transactional
    public void saveOfferServices(long sellerId, long offerId, List<OfferServiceBinding> bindings) {
        OfferRow main = offers.selectById(offerId);
        if (main == null || main.sellerId != sellerId) {
            throw new BizException(ProductError.PRODUCT_OFFER_NOT_FOUND);
        }
        List<OfferServiceBinding> list = bindings == null ? List.of() : bindings;
        if (!list.isEmpty()) {
            // 商家配送的商品一期不提供安装服务（专题“增值服务”订单流程归属）
            ProductSupport.require(
                    main.fulfillmentType == FulfillmentType.PHYSICAL
                            && (main.deliveryModes == null || !main.deliveryModes.contains("SELLER")),
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.serviceMainInvalid"));
        }
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (OfferServiceBinding b : list) {
            OfferRow so = offers.selectById(b.serviceOfferId());
            ProductSupport.require(
                    so != null
                            && so.sellerId == sellerId
                            && so.fulfillmentType == FulfillmentType.SERVICE_APPOINTMENT
                            && seen.add(b.serviceOfferId())
                            && ("INCLUDED".equals(b.mode()) || "OPTIONAL".equals(b.mode())),
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.serviceBindingInvalid"));
        }
        LocalDateTime now = support.now();
        offerServices.delete(new QueryWrapper<OfferServiceRow>().eq("offer_id", offerId));
        for (OfferServiceBinding b : list) {
            OfferServiceRow r = new OfferServiceRow();
            r.id = support.nextId();
            r.offerId = offerId;
            r.serviceOfferId = b.serviceOfferId();
            r.binding = b.mode();
            r.exclusiveGroup = b.exclusiveGroup() == null || b.exclusiveGroup().isBlank() ? null : b.exclusiveGroup();
            r.requiresOnSite = b.requiresOnSite();
            r.sortOrder = b.sortOrder();
            r.createdAt = now;
            r.updatedAt = now;
            offerServices.insert(r);
        }
        shelf.emit(main, OfferChangeType.SERVICES_CHANGED, java.util.Set.of("services"));
    }

    @Override
    @Transactional(readOnly = true)
    public List<OfferServiceBinding> listOfferServices(long sellerId, long offerId) {
        OfferRow main = offers.selectById(offerId);
        if (main == null || main.sellerId != sellerId) {
            throw new BizException(ProductError.PRODUCT_OFFER_NOT_FOUND);
        }
        return offerServices
                .selectList(new QueryWrapper<OfferServiceRow>()
                        .eq("offer_id", offerId)
                        .orderByAsc("sort_order", "id"))
                .stream()
                .map(r -> new OfferServiceBinding(
                        r.serviceOfferId,
                        r.binding,
                        r.exclusiveGroup,
                        Boolean.TRUE.equals(r.requiresOnSite),
                        r.sortOrder == null ? 0 : r.sortOrder))
                .toList();
    }
}
