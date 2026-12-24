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
import com.yuanyuan.product.api.OfferSellerApi;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.api.ShelfBlocker;
import com.yuanyuan.product.api.ValidationIssue;
import com.yuanyuan.product.api.WarrantyView;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.application.catalog.CategoryService;
import com.yuanyuan.product.infrastructure.offer.OfferMapper;
import com.yuanyuan.product.infrastructure.offer.OfferRow;
import com.yuanyuan.product.infrastructure.offer.OfferServiceMapper;
import com.yuanyuan.product.infrastructure.offer.OfferServiceRow;
import com.yuanyuan.product.infrastructure.offer.WarrantyTermsMapper;
import com.yuanyuan.product.infrastructure.offer.WarrantyTermsRow;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 商家商品：保存（新建 / 编辑、快速通道）、上下架、保修条款、列表与编辑页。
 *
 * <p>保存的新建 / 编辑与字段写入在 {@link OfferEditor}，列表与编辑视图查询在 {@link OfferReads}（iteration-5 #895）；本类管接口入口、事务与幂等。
 */
@Service
class OfferService implements OfferSellerApi {

    private final OfferMapper offers;
    private final WarrantyTermsMapper warranties;
    private final OfferShelfService shelf;
    private final EntityTagService entityTags;
    private final BrandAuthorizationService brandAuth;
    private final CategoryService templates;
    private final ProductSupport support;
    private final OfferServiceMapper offerServices;
    private final OfferEditor editor;
    private final OfferReads reads;
    private final OfferDeletionService deletion;

    OfferService(
            OfferMapper offers,
            WarrantyTermsMapper warranties,
            OfferShelfService shelf,
            EntityTagService entityTags,
            BrandAuthorizationService brandAuth,
            CategoryService templates,
            ProductSupport support,
            OfferServiceMapper offerServices,
            OfferEditor editor,
            OfferReads reads,
            OfferDeletionService deletion) {
        this.offers = offers;
        this.warranties = warranties;
        this.shelf = shelf;
        this.entityTags = entityTags;
        this.brandAuth = brandAuth;
        this.templates = templates;
        this.support = support;
        this.offerServices = offerServices;
        this.editor = editor;
        this.reads = reads;
        this.deletion = deletion;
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
            OfferRow o = cmd.offerId() == null ? editor.create(sellerId, cmd) : editor.edit(sellerId, cmd);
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
    public BatchResult deleteOffers(long sellerId, List<Long> offerIds, long operatorId) {
        return deletion.deleteOffers(sellerId, offerIds, operatorId);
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
        return reads.search(q, page);
    }

    @Override
    public OfferEditView getOfferForEdit(long sellerId, long offerId) {
        OfferRow o = offers.selectById(offerId);
        if (o == null || o.deleted() || o.sellerId != sellerId) {
            throw new BizException(ProductError.PRODUCT_OFFER_NOT_FOUND);
        }
        return editView(o);
    }

    OfferEditView editView(OfferRow o) {
        return reads.editView(o);
    }

    // ---------------------------------------------------------------- 搭配服务（迭代 6 切片 6A）

    @Override
    @Transactional
    public void saveOfferServices(long sellerId, long offerId, List<OfferServiceBinding> bindings) {
        OfferRow main = offers.selectById(offerId);
        if (main == null || main.deleted() || main.sellerId != sellerId) {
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
                            && !so.deleted()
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
        if (main == null || main.deleted() || main.sellerId != sellerId) {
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
