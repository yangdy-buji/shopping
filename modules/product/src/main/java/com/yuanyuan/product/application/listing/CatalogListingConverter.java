package com.yuanyuan.product.application.listing;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.product.api.AttrValue;
import com.yuanyuan.product.api.CatalogAdminApi.ReviewSubmissionCommand;
import com.yuanyuan.product.api.CatalogAdminApi.SaveProductCommand;
import com.yuanyuan.product.api.Compliance;
import com.yuanyuan.product.api.ContentReviewStatus;
import com.yuanyuan.product.api.CreatedVia;
import com.yuanyuan.product.api.DataSource;
import com.yuanyuan.product.api.ItemCondition;
import com.yuanyuan.product.api.ListingProtocolApi.ClientType;
import com.yuanyuan.product.api.MediaInput;
import com.yuanyuan.product.api.NetContent;
import com.yuanyuan.product.api.OfferSellerApi;
import com.yuanyuan.product.api.OfferSellerApi.CategoryTemplateView;
import com.yuanyuan.product.api.OfferSellerApi.SaveOfferCommand;
import com.yuanyuan.product.api.OfferSellerApi.TemplateAttr;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.ProductSubmissionApi.SubmitProductCommand;
import com.yuanyuan.product.api.ProductSubmissionApi.SuggestEditCommand;
import com.yuanyuan.product.api.ProductType;
import com.yuanyuan.product.api.ReturnExemptReason;
import com.yuanyuan.product.api.ReturnPolicy;
import com.yuanyuan.product.api.ShipRestriction;
import com.yuanyuan.product.api.SubmissionStatus;
import com.yuanyuan.product.api.VariantAttr;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.application.catalog.CategoryService;
import com.yuanyuan.product.application.catalog.ProductLibraryService;
import com.yuanyuan.product.application.catalog.SubmissionService;
import com.yuanyuan.product.application.offer.BrandAuthorizationService;
import com.yuanyuan.product.application.offer.OfferShelfService;
import com.yuanyuan.product.domain.listing.ListingDocument;
import com.yuanyuan.product.domain.listing.ListingDocument.Image;
import com.yuanyuan.product.domain.listing.ListingDocument.Variant;
import com.yuanyuan.product.infrastructure.catalog.CategoryRow;
import com.yuanyuan.product.infrastructure.catalog.ProductMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductRow;
import com.yuanyuan.product.infrastructure.catalog.ProductSubmissionMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductSubmissionRow;
import com.yuanyuan.product.infrastructure.offer.OfferMapper;
import com.yuanyuan.product.infrastructure.offer.OfferRow;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;

/**
 * {@link ListingConverter} 的实现：经产品提交与 offer 子域（商品数据唯一写入方）生成 offer 草稿与 product_submission。
 *
 * <p>匹配顺序（设计“转换为商品数据”）：GTIN 精确命中产品库；否则品牌 + 型号 + 变体维度全部一致且唯一的 ACTIVE 产品；
 * 同一 sellerSku（或 variants[].offerId）已有并已绑定产品的 offer 视为命中该产品。幂等：产品提交、offer 与修改建议的
 * requestId 都由 submissionNo 派生，重复调用返回同一批记录。
 */
@Component
class CatalogListingConverter implements ListingConverter {

    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {};

    private final ProductMapper products;
    private final OfferMapper offers;
    private final ProductSubmissionMapper productSubmissions;
    private final CategoryService categories;
    private final ProductLibraryService library;
    private final SubmissionService submissions;
    private final OfferSellerApi offerApi;
    private final OfferShelfService shelf;
    private final BrandAuthorizationService brandAuth;
    private final ProductSupport support;

    CatalogListingConverter(
            ProductMapper products,
            OfferMapper offers,
            ProductSubmissionMapper productSubmissions,
            CategoryService categories,
            ProductLibraryService library,
            SubmissionService submissions,
            OfferSellerApi offerApi,
            OfferShelfService shelf,
            BrandAuthorizationService brandAuth,
            ProductSupport support) {
        this.products = products;
        this.offers = offers;
        this.productSubmissions = productSubmissions;
        this.categories = categories;
        this.library = library;
        this.submissions = submissions;
        this.offerApi = offerApi;
        this.shelf = shelf;
        this.brandAuth = brandAuth;
        this.support = support;
    }

    // ------------------------------------------------------------------ 转换

    @Override
    public ConversionResult convert(ConversionRequest req) {
        ListingDocument d = req.document();
        CategoryRow category = categories.category(d.categoryId());
        CategoryTemplateView template = categories.getCategoryTemplate(category.id);
        String detailHtml = ListingContentRenderer.detailHtml(d.description(), d.specifications());

        // 1. 先匹配
        List<VariantMatch> matches = matchVariants(req, d);
        // 2. 未命中的变体合并为一个 NEW_PRODUCT 产品提交
        Long productSubmissionId = submitUnmatched(req, d, category, template, detailHtml, matches);
        // 3. 每个变体一个 offer 草稿（同一 sellerSku 已有则更新）
        List<OfferLink> links = new ArrayList<>();
        for (int i = 0; i < matches.size(); i++) {
            links.add(saveOfferDraft(req, d, i, matches.get(i), productSubmissionId, category, detailHtml));
        }
        // 4. 快速通道：全部命中产品库且各 offer 内容审核已直接通过（品牌在本商家已授权清单中，与 saveOffer 同一判定）
        Set<Long> offerIds = new LinkedHashSet<>();
        links.forEach(l -> offerIds.add(l.offerId()));
        boolean fastTrack = matches.stream().allMatch(m -> m.product() != null)
                && !offerIds.isEmpty()
                && offers.selectByIds(offerIds).stream()
                        .allMatch(o -> ContentReviewStatus.APPROVED.name().equals(o.contentReviewStatus));
        return new ConversionResult(productSubmissionId, links, fastTrack);
    }

    /** 变体的匹配结果：命中的产品（未命中为 null）与同一 sellerSku / offerId 的已有 offer（没有为 null）。 */
    private record VariantMatch(Variant variant, ProductRow product, OfferRow owner) {}

    private List<VariantMatch> matchVariants(ConversionRequest req, ListingDocument d) {
        List<VariantMatch> out = new ArrayList<>(d.variants().size());
        for (Variant v : d.variants()) {
            OfferRow owner = existingOffer(req.sellerId(), v);
            ProductRow p = match(v, req.brandId(), d.modelNumber());
            if (owner != null && owner.productId != null) {
                if (p != null && !p.id.equals(owner.productId)) {
                    throw new BizException(
                            ProductError.PRODUCT_ILLEGAL_STATE,
                            MessageText.variant(
                                    ProductError.PRODUCT_ILLEGAL_STATE,
                                    "sellerSkuBound",
                                    String.valueOf(v.sellerSku())));
                }
                p = p != null ? p : products.selectById(owner.productId);
            }
            if (p != null && !ProductStatus.ACTIVE.name().equals(p.status)) {
                // 停产 / 封禁的产品不能再建 offer：整个提交失败，由调用方收到 409（不静默改为新产品）
                throw new BizException(
                        ProductError.PRODUCT_ILLEGAL_STATE,
                        MessageText.variant(
                                ProductError.PRODUCT_ILLEGAL_STATE,
                                "sellerSkuProductRetired",
                                String.valueOf(v.sellerSku())));
            }
            out.add(new VariantMatch(v, p, owner));
        }
        return out;
    }

    /** 未命中的变体合并为一个多变体 NEW_PRODUCT 产品提交；全部命中时返回 null。 */
    private Long submitUnmatched(
            ConversionRequest req,
            ListingDocument d,
            CategoryRow category,
            CategoryTemplateView template,
            String detailHtml,
            List<VariantMatch> matches) {
        List<SaveProductCommand> variants = new ArrayList<>();
        List<String> skus = new ArrayList<>();
        for (VariantMatch m : matches) {
            if (m.product() == null) {
                variants.add(productCommand(d, m.variant(), req, template, detailHtml));
                skus.add(m.variant().sellerSku());
            }
        }
        if (variants.isEmpty()) {
            return null;
        }
        return submissions.submitNewProduct(
                req.sellerId(),
                new SubmitProductCommand(
                        requestId(req, "new"),
                        category.id,
                        req.brandId(),
                        d.title(),
                        variantAttrIds(d, template),
                        variants,
                        evidence(d),
                        req.listingTaskId(),
                        req.submissionNo(),
                        skus,
                        // 站内员工经发品协议提交（站内助手、工作台、一键上架）时记提交人，「审核须另一人」开关同样约束（platform-spi X3-2）
                        req.operatorId()));
    }

    /** 建 / 更新一个变体的 offer 草稿；命中产品库时内容不一致另生成修改建议（#66）。 */
    private OfferLink saveOfferDraft(
            ConversionRequest req,
            ListingDocument d,
            int i,
            VariantMatch m,
            Long productSubmissionId,
            CategoryRow category,
            String detailHtml) {
        Variant v = m.variant();
        ProductRow p = m.product();
        OfferRow owner = m.owner();
        if (owner != null && owner.productId == null) {
            if (p != null) {
                // 此前版本未命中、本版命中产品库：改绑已有产品，内容审核按快速通道规则
                shelf.bindExistingProduct(owner.id, p, brandAuth.initialReview(req.sellerId(), p));
            } else {
                // 上一版被驳回 / 撤回后的新版本：沿用草稿，改挂到本版的产品提交
                shelf.relinkSubmission(owner.id, productSubmissionId);
            }
        }
        long offerId = offerApi.saveOffer(
                        req.sellerId(), offerCommand(req, d, v, i, owner, p, productSubmissionId, category))
                .offerId();
        applyServiceOptions(req.sellerId(), offerId, d);
        Long editId = p == null ? null : suggestEdit(req, d, v, i, p, detailHtml);
        return new OfferLink(
                v.sellerSku(),
                offerId,
                p == null ? null : p.id,
                p == null ? MatchResult.NEW_PRODUCT : MatchResult.MATCHED,
                editId);
    }

    /**
     * 文档写了 serviceOptions 才整体替换 offer_service（没写不动，写空列表清空；设计“offer 交易配置即时生效”，变更 iteration-5 #278）。
     * 文档只有 serviceOfferId 与 mode：同一服务保留后台配置的互斥组、依赖上门与排序；内容没变不写库，不发 OfferChanged。
     */
    private void applyServiceOptions(long sellerId, long offerId, ListingDocument d) {
        if (!d.serviceOptionsDeclared()) {
            return;
        }
        List<OfferSellerApi.OfferServiceBinding> current = offerApi.listOfferServices(sellerId, offerId);
        List<OfferSellerApi.OfferServiceBinding> next = mergeServiceOptions(current, d.serviceOptions());
        if (!new java.util.HashSet<>(next).equals(new java.util.HashSet<>(current))) {
            offerApi.saveOfferServices(sellerId, offerId, next);
        }
    }

    static List<OfferSellerApi.OfferServiceBinding> mergeServiceOptions(
            List<OfferSellerApi.OfferServiceBinding> current, List<ListingDocument.ServiceOption> options) {
        Map<Long, OfferSellerApi.OfferServiceBinding> byService = new LinkedHashMap<>();
        current.forEach(b -> byService.put(b.serviceOfferId(), b));
        List<OfferSellerApi.OfferServiceBinding> out = new ArrayList<>();
        for (int i = 0; i < options.size(); i++) {
            ListingDocument.ServiceOption o = options.get(i);
            OfferSellerApi.OfferServiceBinding old = byService.get(o.serviceOfferId());
            out.add(new OfferSellerApi.OfferServiceBinding(
                    o.serviceOfferId(),
                    o.mode(),
                    old == null ? null : old.exclusiveGroup(),
                    old != null && old.requiresOnSite(),
                    old == null ? i : old.sortOrder()));
        }
        return out;
    }

    private OfferRow existingOffer(long sellerId, Variant v) {
        if (v.offerId() != null) {
            OfferRow o = offers.selectById(v.offerId());
            if (o == null || o.deleted() || o.sellerId != sellerId) {
                throw new BizException(ProductError.PRODUCT_OFFER_NOT_FOUND);
            }
            return o;
        }
        return offers.selectOne(new QueryWrapper<OfferRow>()
                .eq("seller_id", sellerId)
                .eq("seller_sku", v.sellerSku())
                .eq("deleted_id", 0)
                .last("LIMIT 1"));
    }

    /** GTIN 精确；否则品牌 + 型号 + 变体维度全部一致且唯一的 ACTIVE 产品（同型号不同颜色不会绑错）。 */
    private ProductRow match(Variant v, Long brandId, String modelNumber) {
        if (v.gtin() != null) {
            ProductRow p = products.selectOne(new QueryWrapper<ProductRow>()
                    .eq("gtin", v.gtin())
                    .eq("deleted_id", 0)
                    .last("LIMIT 1"));
            if (p != null) {
                return p;
            }
        }
        if (brandId == null || ProductSupport.blank(modelNumber)) {
            return null;
        }
        List<ProductRow> hits = library.productsByModel(brandId, modelNumber, null, ProductStatus.ACTIVE).stream()
                .filter(p -> sameVariant(p, v))
                .toList();
        return hits.size() == 1 ? hits.getFirst() : null;
    }

    private boolean sameVariant(ProductRow p, Variant v) {
        List<VariantAttr> attrs = support.readList(p.variantAttrs, ProductLibraryService.VARIANTS);
        Map<Long, com.yuanyuan.product.infrastructure.catalog.AttributeRow> defs = categories.attributesById(
                attrs.stream().map(VariantAttr::attrId).toList());
        if (attrs.size() != v.variantAttrs().size()) {
            return false;
        }
        for (VariantAttr a : attrs) {
            var def = defs.get(a.attrId());
            String mine = def == null ? null : v.variantAttrs().get(def.code);
            if (mine == null || !mine.equalsIgnoreCase(a.value())) {
                return false;
            }
        }
        return true;
    }

    private SaveOfferCommand offerCommand(
            ConversionRequest req,
            ListingDocument d,
            Variant v,
            int index,
            OfferRow owner,
            ProductRow product,
            Long productSubmissionId,
            CategoryRow category) {
        ListingDocument.Offer o = d.offer();
        ReturnPolicy rp = returnPolicy(o == null ? null : o.returnPolicy(), category);
        Integer handling = v.handlingDays() != null ? v.handlingDays() : category.defaultHandlingDays;
        boolean create = owner == null;
        return new SaveOfferCommand(
                requestId(req, "o" + index),
                create ? null : owner.id,
                null,
                create && product != null ? product.id : null,
                create && product == null ? productSubmissionId : null,
                v.sellerSku(),
                o == null || o.itemCondition() == null ? ItemCondition.NEW : ItemCondition.valueOf(o.itemCondition()),
                null,
                o == null ? null : FulfillmentType.parse(o.fulfillmentType()).orElse(null),
                o == null ? null : o.fulfillmentConfig(),
                o == null
                        ? null
                        : o.deliveryModes().stream()
                                .map(m -> DeliveryBy.parse(m).orElse(null))
                                .toList(),
                o == null ? null : o.freightTemplateId(),
                handling,
                o == null ? null : o.warrantyTermsId(),
                rp,
                false,
                o == null ? null : o.titleSuffix(),
                createdVia(req.clientType()),
                false,
                req.publishIntent());
    }

    /**
     * 文档未写退货政策用类目默认（offer 子域只在已绑定产品时回落类目默认，待审核产品的草稿须在这里补上）。两者都没有时返回 null，
     * saveOffer 会拒绝；校验器按 {@code ListingCatalog.Category#returnPolicyResolvable} 同一判定先报 FIELD_REQUIRED
     * offer.returnPolicy，通过校验的文档不会走到这里（变更 iteration-5 #793）。
     */
    private ReturnPolicy returnPolicy(ListingDocument.ReturnPolicy doc, CategoryRow category) {
        ReturnPolicy def = support.read(category.defaultReturnPolicy, ReturnPolicy.class);
        if (doc == null) {
            return def;
        }
        boolean returnable = doc.returnable() != null ? doc.returnable() : def == null || def.returnable();
        int days = doc.returnDays() != null ? doc.returnDays() : def == null ? 0 : def.returnDays();
        boolean buyerPays = doc.buyerPaysReturnShipping() != null
                ? doc.buyerPaysReturnShipping()
                : def != null && def.buyerPaysReturnShipping();
        // 生鲜的质量问题时限不在发品文档里，沿用类目默认（cn-#145）
        Integer qualityHours = def == null || returnable ? null : def.qualityHours();
        return new ReturnPolicy(
                returnable,
                qualityHours == null ? days : 0,
                buyerPays,
                // 没有版本时售后把“不可退”当成平台默认的可退，所以类目没有默认也要写版本（cn-#167）
                def == null || def.policyVersion() == null ? "listing" : def.policyVersion(),
                qualityHours,
                returnable ? null : exemptReason(doc.exemptReason()));
    }

    /** 校验器已检查取值；认不出的按没写处理，由 saveOffer 拒绝。 */
    private static ReturnExemptReason exemptReason(String code) {
        return Arrays.stream(ReturnExemptReason.values())
                .filter(r -> r.name().equals(code))
                .findFirst()
                .orElse(null);
    }

    static CreatedVia createdVia(ClientType t) {
        return switch (t) {
            case API, MCP -> CreatedVia.OPEN_API;
            case AGENT_INTERNAL, SELECTION -> CreatedVia.AGENT;
            case WORKBENCH -> CreatedVia.IMPORT;
        };
    }

    private static String requestId(ConversionRequest req, String suffix) {
        return "listing:" + req.submissionNo() + ":" + suffix;
    }

    // ------------------------------------------------------------------ 产品内容映射

    private SaveProductCommand productCommand(
            ListingDocument d, Variant v, ConversionRequest req, CategoryTemplateView template, String detailHtml) {
        String fulfillment = d.offer() == null ? null : d.offer().fulfillmentType();
        ProductType type =
                fulfillment == null || FulfillmentType.parse(fulfillment).orElse(null) == FulfillmentType.PHYSICAL
                        ? ProductType.GOODS
                        : ProductType.VIRTUAL;
        List<MediaInput> media = media(d, v, req.rehostedImages());
        return new SaveProductCommand(
                null,
                null,
                null,
                0,
                type,
                v.gtin(),
                req.brandId(),
                d.modelNumber(),
                d.title(),
                variantAttrs(v, template),
                attrValues(d, template),
                media.isEmpty() ? null : media.getFirst().url(),
                media,
                detailHtml,
                null,
                v.weightLb(),
                null,
                compliance(d.compliance()),
                shipRestriction(d),
                DataSource.SELLER,
                d.keyFeatures(),
                d.inTheBox().isEmpty() ? null : d.inTheBox(),
                d.netContent() == null
                        ? null
                        : new NetContent(
                                d.netContent().value(),
                                d.netContent().unit(),
                                d.netContent().unitCount()),
                req.operatorId() == null ? 0L : req.operatorId());
    }

    /** 适用于该变体的图片（variantSkus 为空表示全部变体），主图在前；地址换成转存后的平台地址。 */
    static List<MediaInput> media(ListingDocument d, Variant v, Map<String, String> rehosted) {
        List<MediaInput> main = new ArrayList<>();
        List<MediaInput> gallery = new ArrayList<>();
        for (Image img : d.images()) {
            // 上传图片（uploadId，#384）只有转存后的平台地址；没有转存结果的跳过
            String src = img.url() != null
                    ? rehosted.getOrDefault(img.url(), img.url())
                    : img.uploadId() == null ? null : rehosted.get(ListingProtocolService.uploadKey(img.uploadId()));
            if (src == null
                    || (!img.variantSkus().isEmpty() && !img.variantSkus().contains(v.sellerSku()))) {
                continue;
            }
            MediaInput m = new MediaInput("IMAGE", src, img.altText());
            ("MAIN".equals(img.role()) ? main : gallery).add(m);
        }
        List<MediaInput> out = new ArrayList<>(main);
        out.addAll(gallery);
        return out;
    }

    private static List<Long> variantAttrIds(ListingDocument d, CategoryTemplateView template) {
        Set<String> codes = d.variants().isEmpty()
                ? Set.of()
                : d.variants().getFirst().variantAttrs().keySet();
        return template.attributes().stream()
                .filter(a -> codes.contains(a.code()))
                .map(TemplateAttr::attributeId)
                .toList();
    }

    private static List<VariantAttr> variantAttrs(Variant v, CategoryTemplateView template) {
        List<VariantAttr> out = new ArrayList<>();
        for (Map.Entry<String, String> e : v.variantAttrs().entrySet()) {
            TemplateAttr a = attr(template, e.getKey());
            out.add(new VariantAttr(a.attributeId(), valueId(a, e.getValue()), e.getValue()));
        }
        return out;
    }

    private static List<AttrValue> attrValues(ListingDocument d, CategoryTemplateView template) {
        List<AttrValue> out = new ArrayList<>();
        for (Map.Entry<String, ListingDocument.AttrValue> e : d.attributes().entrySet()) {
            TemplateAttr a = attr(template, e.getKey());
            ListingDocument.AttrValue v = e.getValue();
            switch (a.inputType()) {
                case SINGLE, MULTI ->
                    out.add(new AttrValue(
                            a.attributeId(),
                            v.values().stream().map(x -> valueId(a, x)).toList(),
                            null,
                            null));
                case NUMBER -> out.add(new AttrValue(a.attributeId(), List.of(), null, v.number()));
                default -> out.add(new AttrValue(a.attributeId(), List.of(), String.join(", ", v.values()), null));
            }
        }
        return out;
    }

    private static TemplateAttr attr(CategoryTemplateView template, String code) {
        return template.attributes().stream()
                .filter(a -> a.code().equals(code))
                .findFirst()
                .orElseThrow(() -> new BizException(
                        ProductError.PRODUCT_ATTRIBUTE_NOT_FOUND,
                        MessageText.variant(
                                ProductError.PRODUCT_ATTRIBUTE_NOT_FOUND, "notInCategory", String.valueOf(code))));
    }

    private static long valueId(TemplateAttr a, String value) {
        return a.values().stream()
                .filter(x -> x.value().equalsIgnoreCase(value.trim()))
                .findFirst()
                .orElseThrow(() -> new BizException(
                        ProductError.PRODUCT_ATTRIBUTE_NOT_FOUND,
                        MessageText.variant(
                                ProductError.PRODUCT_ATTRIBUTE_NOT_FOUND,
                                "valueNotAllowed",
                                String.valueOf(value),
                                String.valueOf(a.code()))))
                .valueId();
    }

    static Compliance compliance(ListingDocument.Compliance c) {
        if (c == null) {
            return null;
        }
        return new Compliance(
                c.prop65() == null
                        ? null
                        : new Compliance.Prop65(
                                Boolean.TRUE.equals(c.prop65().required()),
                                c.prop65().warningType(),
                                c.prop65().chemicals()),
                c.hazmat() == null
                        ? null
                        : new Compliance.Hazmat(
                                c.hazmat().hazmat(),
                                c.hazmat().hazmatClass(),
                                c.hazmat().unNumber()),
                c.batteries() == null
                        ? null
                        : new Compliance.Batteries(
                                c.batteries().type(),
                                c.batteries().packing(),
                                c.batteries().wattHours()),
                c.children() == null
                        ? null
                        : new Compliance.Children(
                                Boolean.TRUE.equals(c.children().childrenProduct()),
                                c.children().cpsiaCertNo(),
                                c.children().minAgeMonths()),
                c.ageRestricted() == null || c.ageRestricted().minAge() == null
                        ? null
                        : new Compliance.AgeRestriction(c.ageRestricted().minAge()),
                null);
    }

    static ShipRestriction shipRestriction(ListingDocument d) {
        ListingDocument.ShipRestriction s = d.shipRestriction();
        String hazmatClass = d.compliance() == null || d.compliance().hazmat() == null
                ? null
                : d.compliance().hazmat().hazmatClass();
        if (s == null && hazmatClass == null) {
            return null;
        }
        return new ShipRestriction(
                s == null ? Set.of() : s.blockedStates(),
                s != null && Boolean.TRUE.equals(s.noPoBox()),
                s != null && Boolean.TRUE.equals(s.noApoFpo()),
                hazmatClass);
    }

    /** Sources 中的网址作为审核证据（其余条目只在原文中保留）。 */
    private static List<String> evidence(ListingDocument d) {
        List<String> out = new ArrayList<>();
        for (String s : d.sources()) {
            String first = s.trim().split("\\s+")[0];
            if (first.startsWith("http://") || first.startsWith("https://")) {
                out.add(first.length() > 512 ? first.substring(0, 512) : first);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ 修改建议

    /**
     * 命中产品库时，文档中的产品内容（标题、卖点、包装清单、图文、型号、毛重）与产品库不一致则生成 EDIT_SUGGESTION，不阻塞 offer。
     * 图片不比较（转存后地址必然不同，图片修改走运营或后续的图片比对）。
     */
    private Long suggestEdit(
            ConversionRequest req, ListingDocument d, Variant v, int index, ProductRow p, String detailHtml) {
        Map<String, Object> fields = diff(d, v, p, detailHtml, library.detailOf(p.id));
        if (fields.isEmpty()) {
            return null;
        }
        return submissions.suggestEdit(
                req.sellerId(),
                new SuggestEditCommand(requestId(req, "e" + index), p.id, fields, evidence(d), req.operatorId()));
    }

    Map<String, Object> diff(ListingDocument d, Variant v, ProductRow p, String detailHtml, String currentDetail) {
        Map<String, Object> fields = new LinkedHashMap<>();
        if (d.title() != null && !d.title().trim().equals(p.title)) {
            fields.put("title", d.title().trim());
        }
        if (!d.keyFeatures().isEmpty() && !d.keyFeatures().equals(support.readList(p.bulletPoints, STRINGS))) {
            fields.put("bulletPoints", d.keyFeatures());
        }
        if (!d.inTheBox().isEmpty() && !d.inTheBox().equals(support.readList(p.inTheBox, STRINGS))) {
            fields.put("inTheBox", d.inTheBox());
        }
        if (!ProductSupport.blank(detailHtml) && !detailHtml.equals(currentDetail)) {
            fields.put("detailHtml", detailHtml);
        }
        if (!ProductSupport.blank(d.modelNumber()) && !d.modelNumber().equals(p.modelNumber)) {
            fields.put("modelNumber", d.modelNumber());
        }
        if (v.weightLb() != null && (p.weightLb == null || v.weightLb().compareTo(p.weightLb) != 0)) {
            fields.put("weightLb", v.weightLb());
        }
        return fields;
    }

    // ------------------------------------------------------------------ 联动

    @Override
    public void withdraw(long sellerId, String submissionNo, Long productSubmissionId) {
        if (pending(productSubmissionId)) {
            submissions.withdraw(sellerId, productSubmissionId);
        }
    }

    @Override
    public void reject(
            long sellerId, String submissionNo, Long productSubmissionId, long reviewerId, String reviewNote) {
        if (pending(productSubmissionId)) {
            submissions.review(new ReviewSubmissionCommand(
                    productSubmissionId,
                    false,
                    ProductSupport.blank(reviewNote) ? "Rejected in listing review." : reviewNote,
                    null,
                    reviewerId));
        }
    }

    @Override
    public void approve(long sellerId, String submissionNo, List<Long> offerIds, Long reviewerId) {
        for (OfferRow o : offerIds.isEmpty() ? List.<OfferRow>of() : offers.selectByIds(offerIds)) {
            if (o.sellerId == sellerId
                    && o.productId != null
                    && ContentReviewStatus.PENDING.name().equals(o.contentReviewStatus)) {
                shelf.reviewContent(o.id, true, "Approved with listing " + submissionNo + ".");
            }
        }
    }

    private boolean pending(Long productSubmissionId) {
        if (productSubmissionId == null) {
            return false;
        }
        ProductSubmissionRow s = productSubmissions.selectById(productSubmissionId);
        return s != null && SubmissionStatus.PENDING.name().equals(s.status);
    }
}
