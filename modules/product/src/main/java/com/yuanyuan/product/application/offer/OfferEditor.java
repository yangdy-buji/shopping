package com.yuanyuan.product.application.offer;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.product.OfferChangeType;
import com.yuanyuan.product.api.ContentReviewStatus;
import com.yuanyuan.product.api.CreatedVia;
import com.yuanyuan.product.api.ItemCondition;
import com.yuanyuan.product.api.OfferSellerApi.SaveOfferCommand;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.ProductType;
import com.yuanyuan.product.api.ReturnPolicy;
import com.yuanyuan.product.api.SaleMode;
import com.yuanyuan.product.api.SubmissionStatus;
import com.yuanyuan.product.api.SubmissionType;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.domain.listing.ListingCatalog;
import com.yuanyuan.product.domain.offer.OfferShelfPolicy;
import com.yuanyuan.product.infrastructure.catalog.CategoryMapper;
import com.yuanyuan.product.infrastructure.catalog.CategoryRow;
import com.yuanyuan.product.infrastructure.catalog.ProductMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductRow;
import com.yuanyuan.product.infrastructure.catalog.ProductSubmissionMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductSubmissionRow;
import com.yuanyuan.product.infrastructure.offer.OfferMapper;
import com.yuanyuan.product.infrastructure.offer.OfferRow;
import com.yuanyuan.product.infrastructure.offer.WarrantyTermsMapper;
import com.yuanyuan.product.infrastructure.offer.WarrantyTermsRow;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

/** 报价保存：新建、编辑、字段写入与变更字段比对（从 {@link OfferService} 拆出，iteration-5 #895）；事务与幂等在 OfferService.saveOffer。 */
@Component
class OfferEditor {

    private final OfferMapper offers;
    private final ProductMapper products;
    private final CategoryMapper categories;
    private final ProductSubmissionMapper submissions;
    private final WarrantyTermsMapper warranties;
    private final OfferShelfService shelf;
    private final BrandAuthorizationService brandAuth;
    private final ProductSupport support;

    OfferEditor(
            OfferMapper offers,
            ProductMapper products,
            CategoryMapper categories,
            ProductSubmissionMapper submissions,
            WarrantyTermsMapper warranties,
            OfferShelfService shelf,
            BrandAuthorizationService brandAuth,
            ProductSupport support) {
        this.offers = offers;
        this.products = products;
        this.categories = categories;
        this.submissions = submissions;
        this.warranties = warranties;
        this.shelf = shelf;
        this.brandAuth = brandAuth;
        this.support = support;
    }

    /**
     * 新建 offer（草稿）：挂已有产品（须启用中）或挂本卖家待审核的新产品提交，二者只能选一。内容审核初始状态按品牌授权判定（挂提交的为待审），
     * 其余字段按请求填写；卖家 SKU 重复时报重复错误。建好后发 offer 变更（CREATED）。
     */
    OfferRow create(long sellerId, SaveOfferCommand cmd) {
        ProductRow product = null;
        ProductSubmissionRow submission = null;
        if (cmd.productId() != null) {
            ProductSupport.require(
                    cmd.submissionId() == null,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.productOrSubmission"));
            product = products.selectById(cmd.productId());
            if (product == null || product.deleted()) {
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

    OfferRow edit(long sellerId, SaveOfferCommand cmd) {
        OfferRow o = offers.selectById(cmd.offerId());
        if (o == null || o.deleted() || o.sellerId != sellerId) {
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
        ProductSupport.require(
                rp == null || rp.qualityHoursValid(),
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.qualityHours"));
        rp = rp.withNormalizedReason();
        if (SiteContext.chinaSite() && cmd.fulfillmentType() == FulfillmentType.PHYSICAL) {
            // 是否支持七天无理由由发品人按商品定；不支持只能是法定的几类，天数不能少于七天（cn-#167）
            ProductSupport.require(
                    rp.meetsChinaMinDays(),
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.returnDaysMin"));
            ProductSupport.require(
                    rp.exemptionStated(),
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.exemptReasonRequired"));
        }
        // 在售商品不再走上架检查，生鲜改回普通退货政策要在保存时拦（cn-#145）；没上架的由上架检查提示
        if (OfferStatus.ON_SHELF.name().equals(o.status) && product != null && !rp.usableForPerishable()) {
            CategoryRow c = categories.selectById(product.categoryId);
            ProductSupport.require(
                    c == null || !ListingCatalog.PERISHABLE.equals(c.restrictedType),
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.perishablePolicy"));
        }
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
            diff(out, "returnPolicy.qualityHours", ra.qualityHours(), rb.qualityHours());
            diff(out, "returnPolicy.exemptReason", ra.exemptReason(), rb.exemptReason());
        }
        return out;
    }

    private static void diff(Set<String> out, String field, Object a, Object b) {
        if (!Objects.equals(a, b)) {
            out.add(field);
        }
    }
}
