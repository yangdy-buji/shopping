package com.yuanyuan.product.application.catalog;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.product.api.AttrValue;
import com.yuanyuan.product.api.CatalogAdminApi.ReviewResult;
import com.yuanyuan.product.api.CatalogAdminApi.ReviewSubmissionCommand;
import com.yuanyuan.product.api.CatalogAdminApi.SaveFamilyCommand;
import com.yuanyuan.product.api.CatalogAdminApi.SaveProductCommand;
import com.yuanyuan.product.api.CatalogAdminApi.SubmissionQuery;
import com.yuanyuan.product.api.CatalogAdminApi.SubmissionView;
import com.yuanyuan.product.api.DataSource;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.ProductSubmissionApi;
import com.yuanyuan.product.api.SubmissionStatus;
import com.yuanyuan.product.api.SubmissionType;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.application.offer.OfferShelfService;
import com.yuanyuan.product.domain.catalog.Gtins;
import com.yuanyuan.product.domain.catalog.ProductMatching;
import com.yuanyuan.product.infrastructure.catalog.ProductAttributeValueMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductAttributeValueRow;
import com.yuanyuan.product.infrastructure.catalog.ProductMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductRow;
import com.yuanyuan.product.infrastructure.catalog.ProductSubmissionMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductSubmissionRow;
import com.yuanyuan.product.infrastructure.offer.OfferMapper;
import com.yuanyuan.product.infrastructure.offer.OfferRow;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

/** 先匹配后建品：匹配、新产品提交与修改建议、运营审核（通过时同一事务建品并回填关联 offer）。 */
@Service
public class SubmissionService implements ProductSubmissionApi {

    private static final int MAX_MATCHES = 20;
    private static final Set<String> EDITABLE = Set.of(
            "title", "modelNumber", "mainImage", "bulletPoints", "inTheBox", "detailHtml", "weightLb", "taxCode");
    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {};
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    private final ProductSubmissionMapper submissions;
    private final ProductMapper products;
    private final ProductAttributeValueMapper attrValues;
    private final OfferMapper offers;
    private final ProductLibraryService library;
    private final CategoryService catalog;
    private final OfferShelfService shelf;
    private final ProductSupport support;
    private final ListingProductBinding listingBinding;
    private final ObjectProvider<SysConfig> config;

    /** 开启后后台员工提交的产品不能由提交人本人审核通过（主流做法：发布与审核分离；默认关闭，上线前打开，变更 iteration-5 #778）。 */
    public static final String REQUIRE_DIFFERENT_REVIEWER = "product.review.require-different-reviewer";

    SubmissionService(
            ProductSubmissionMapper submissions,
            ProductMapper products,
            ProductAttributeValueMapper attrValues,
            OfferMapper offers,
            ProductLibraryService library,
            CategoryService catalog,
            OfferShelfService shelf,
            ProductSupport support,
            ListingProductBinding listingBinding,
            ObjectProvider<SysConfig> config) {
        this.submissions = submissions;
        this.products = products;
        this.attrValues = attrValues;
        this.offers = offers;
        this.library = library;
        this.catalog = catalog;
        this.shelf = shelf;
        this.support = support;
        this.listingBinding = listingBinding;
        this.config = config;
    }

    // ---------- 匹配 ----------

    /** 匹配候选：产品、得分与命中方式（GTIN / 型号 / 模糊）。 */
    private record MatchCandidate(ProductRow row, BigDecimal score, String by) {}

    /** 先 GTIN 精确，未命中再品牌 + 型号 + 关键属性，仍未命中才关键词模糊；封禁产品不返回。 */
    @Override
    public List<ProductMatchView> matchProducts(long sellerId, ProductMatchQuery q) {
        List<MatchCandidate> found = matchByGtin(q);
        if (found.isEmpty()) {
            found = matchByModel(q);
        }
        if (found.isEmpty()) {
            found = matchByKeyword(q);
        }
        Map<Long, MatchCandidate> byId = new HashMap<>();
        found.forEach(c -> byId.put(c.row().id, c));
        byId.values().removeIf(c -> ProductStatus.BLOCKED.name().equals(c.row().status));
        Set<Long> mine = byId.isEmpty()
                ? Set.of()
                : offers
                        .selectList(new QueryWrapper<OfferRow>()
                                .select("product_id")
                                .eq("seller_id", sellerId)
                                .eq("deleted_id", 0)
                                .in("product_id", byId.keySet()))
                        .stream()
                        .map(o -> o.productId)
                        .collect(Collectors.toSet());
        return byId.values().stream()
                .sorted(Comparator.comparing(MatchCandidate::score).reversed().thenComparing(c -> c.row().id))
                .limit(MAX_MATCHES)
                .map(c -> matchView(c, mine.contains(c.row().id)))
                .toList();
    }

    private ProductMatchView matchView(MatchCandidate c, boolean alreadySelling) {
        ProductRow p = c.row();
        return new ProductMatchView(
                p.id,
                p.familyId,
                p.title,
                p.gtin,
                p.mainImage,
                support.readList(p.variantAttrs, ProductLibraryService.VARIANTS),
                c.score(),
                c.by(),
                alreadySelling,
                ProductStatus.valueOf(p.status));
    }

    private List<MatchCandidate> matchByGtin(ProductMatchQuery q) {
        if (ProductSupport.blank(q.gtin())) {
            return List.of();
        }
        ProductRow p = products.selectOne(new QueryWrapper<ProductRow>()
                .eq("gtin", Gtins.normalize(q.gtin()))
                .eq("deleted_id", 0));
        return p == null
                ? List.of()
                : List.of(new MatchCandidate(p, BigDecimal.ONE.setScale(2), ProductMatching.BY_GTIN));
    }

    /** 同品牌、型号规范化后相等；得分按关键属性的吻合程度。 */
    private List<MatchCandidate> matchByModel(ProductMatchQuery q) {
        if (q.brandId() == null || ProductSupport.blank(q.modelNumber())) {
            return List.of();
        }
        Map<Long, String> wanted = normalizedAttrs(q.keyAttrs());
        List<MatchCandidate> out = new ArrayList<>();
        for (ProductRow p : library.productsByModel(q.brandId(), q.modelNumber(), q.categoryId(), null)) {
            out.add(new MatchCandidate(
                    p, ProductMatching.modelScore(wanted, actualAttrs(p.id)), ProductMatching.BY_MODEL));
        }
        return out;
    }

    /** 关键词（缺省用型号）里最长的词做 LIKE 初筛，再按模糊得分保留正分。 */
    private List<MatchCandidate> matchByKeyword(ProductMatchQuery q) {
        String text = ProductSupport.blank(q.keyword()) ? q.modelNumber() : q.keyword();
        if (ProductSupport.blank(text)) {
            return List.of();
        }
        String longest = java.util.Arrays.stream(text.split("[^A-Za-z0-9]+"))
                .max(Comparator.comparingInt(String::length))
                .orElse(text);
        List<ProductRow> candidates = products.selectList(new QueryWrapper<ProductRow>()
                .eq("deleted_id", 0)
                .eq(q.categoryId() != null, "category_id", q.categoryId())
                .eq(q.brandId() != null, "brand_id", q.brandId())
                .and(w -> w.like("title", longest).or().like("model_number", longest))
                .last("LIMIT 200"));
        List<MatchCandidate> out = new ArrayList<>();
        for (ProductRow p : candidates) {
            BigDecimal s =
                    ProductMatching.fuzzyScore(text, p.title + " " + (p.modelNumber == null ? "" : p.modelNumber));
            if (s.signum() > 0) {
                out.add(new MatchCandidate(p, s, ProductMatching.BY_FUZZY));
            }
        }
        return out;
    }

    private static Map<Long, String> normalizedAttrs(List<AttrValue> attrs) {
        Map<Long, String> out = new HashMap<>();
        if (attrs != null) {
            for (AttrValue a : attrs) {
                String v = a.valueIds() != null && !a.valueIds().isEmpty()
                        ? String.valueOf(a.valueIds().getFirst())
                        : a.number() != null ? a.number().stripTrailingZeros().toPlainString() : a.text();
                if (v != null) {
                    out.put(a.attrId(), v.trim().toUpperCase(Locale.ROOT));
                }
            }
        }
        return out;
    }

    private Map<Long, String> actualAttrs(long productId) {
        Map<Long, String> out = new HashMap<>();
        for (ProductAttributeValueRow r :
                attrValues.selectList(new QueryWrapper<ProductAttributeValueRow>().eq("product_id", productId))) {
            String v = r.valueId != null
                    ? String.valueOf(r.valueId)
                    : r.numValue != null ? r.numValue.stripTrailingZeros().toPlainString() : r.textValue;
            if (v != null) {
                out.putIfAbsent(r.attributeId, v.trim().toUpperCase(Locale.ROOT));
            }
        }
        return out;
    }

    // ---------- 提交 ----------

    @Override
    @Transactional
    public long submitNewProduct(long sellerId, SubmitProductCommand cmd) {
        return support.idempotent(cmd.requestId(), "SUBMIT_PRODUCT", () -> {
            catalog.listableLeaf(cmd.categoryId());
            ProductSupport.require(
                    !ProductSupport.blank(cmd.familyName()),
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.familyNameRequired"));
            ProductSupport.require(
                    cmd.variants() != null && !cmd.variants().isEmpty(),
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.variantsRequired"));
            if (cmd.brandId() != null) {
                catalog.brand(cmd.brandId());
            }
            if (cmd.variantSellerSkus() != null) {
                ProductSupport.require(
                        cmd.variantSellerSkus().size() == cmd.variants().size()
                                && cmd.variantSellerSkus().stream().noneMatch(ProductSupport::blank)
                                && Set.copyOf(cmd.variantSellerSkus()).size()
                                        == cmd.variantSellerSkus().size(),
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.variantSellerSkus"));
            }
            for (SaveProductCommand v : cmd.variants()) {
                ProductSupport.require(
                        !ProductSupport.blank(v.title()) && v.type() != null,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.variantFieldsRequired"));
                String gtin = Gtins.normalize(v.gtin());
                if (gtin != null
                        && products.selectCount(new QueryWrapper<ProductRow>()
                                        .eq("gtin", gtin)
                                        .eq("deleted_id", 0))
                                > 0) {
                    // GTIN 命中产品库应直接建 offer，而不是提交新产品
                    throw new BizException(ProductError.PRODUCT_GTIN_TAKEN);
                }
            }
            return insert(
                    sellerId,
                    SubmissionType.NEW_PRODUCT,
                    null,
                    support.write(cmd),
                    cmd.evidenceUrls(),
                    cmd.listingTaskId(),
                    cmd.listingSubmissionNo(),
                    cmd.submittedBy());
        });
    }

    @Override
    @Transactional
    public long suggestEdit(long sellerId, SuggestEditCommand cmd) {
        return support.idempotent(cmd.requestId(), "SUGGEST_EDIT", () -> {
            library.product(cmd.productId());
            ProductSupport.require(
                    cmd.fields() != null
                            && !cmd.fields().isEmpty()
                            && EDITABLE.containsAll(cmd.fields().keySet()),
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.suggestFields"));
            return insert(
                    sellerId,
                    SubmissionType.EDIT_SUGGESTION,
                    cmd.productId(),
                    support.write(cmd.fields()),
                    cmd.evidenceUrls(),
                    null,
                    null,
                    cmd.submittedBy());
        });
    }

    private long insert(
            long sellerId,
            SubmissionType type,
            Long target,
            String payload,
            List<String> evidence,
            Long listingTaskId,
            String listingSubmissionNo,
            Long submittedBy) {
        LocalDateTime now = support.now();
        ProductSubmissionRow s = new ProductSubmissionRow();
        s.id = support.nextId();
        s.sellerId = sellerId;
        s.submissionType = type.name();
        s.targetProductId = target;
        s.payload = payload;
        s.evidence = support.write(evidence);
        s.listingTaskId = listingTaskId;
        s.listingSubmissionNo = listingSubmissionNo;
        s.submittedBy = submittedBy;
        s.status = SubmissionStatus.PENDING.name();
        s.version = 0;
        s.createdAt = now;
        s.updatedAt = now;
        submissions.insert(s);
        return s.id;
    }

    @Override
    @Transactional
    public void withdraw(long sellerId, long submissionId) {
        ProductSubmissionRow s = submission(submissionId);
        if (s.sellerId != sellerId) {
            throw new BizException(ProductError.PRODUCT_SUBMISSION_NOT_FOUND);
        }
        transition(s, SubmissionStatus.WITHDRAWN, null, null, null);
    }

    @Override
    public PageResult<SubmissionView> mySubmissions(long sellerId, SubmissionStatus status, PageQuery page) {
        return list(new SubmissionQuery(status, null, sellerId), page);
    }

    public PageResult<SubmissionView> list(SubmissionQuery q, PageQuery page) {
        QueryWrapper<ProductSubmissionRow> w = new QueryWrapper<ProductSubmissionRow>()
                .eq(
                        q.status() != null,
                        "status",
                        q.status() == null ? null : q.status().name())
                .eq(
                        q.type() != null,
                        "submission_type",
                        q.type() == null ? null : q.type().name())
                .eq(q.sellerId() != null, "seller_id", q.sellerId());
        long total = submissions.selectCount(w);
        List<ProductSubmissionRow> rows =
                submissions.selectList(w.orderByAsc("created_at").last(ProductLibraryService.limit(page)));
        return PageResult.of(rows.stream().map(this::view).toList(), total, page);
    }

    public SubmissionView get(long submissionId) {
        return view(submission(submissionId));
    }

    private SubmissionView view(ProductSubmissionRow s) {
        List<Long> offerIds =
                offers.selectList(new QueryWrapper<OfferRow>().select("id").eq("submission_id", s.id)).stream()
                        .map(o -> o.id)
                        .toList();
        return new SubmissionView(
                s.id,
                s.sellerId,
                SubmissionType.valueOf(s.submissionType),
                s.targetProductId,
                s.payload,
                support.readList(s.evidence, STRINGS),
                SubmissionStatus.valueOf(s.status),
                s.reviewNote,
                s.resultProductId,
                s.listingTaskId,
                offerIds,
                ProductSupport.instant(s.createdAt),
                ProductSupport.instant(s.updatedAt));
    }

    // ---------- 审核 ----------

    private boolean requireDifferentReviewer() {
        SysConfig c = config.getIfAvailable();
        return c != null && c.getBoolean(REQUIRE_DIFFERENT_REVIEWER, false);
    }

    /**
     * 开启“审核须另一人”时，员工本人提交的不能本人通过；没有提交人的（开放接口 / MCP 的发品协议提交）不受限。驳回不受限（等同撤回）。
     * 站内员工经发品协议提交（站内助手、工作台、选品一键上架）时 submittedBy 为该员工，同样受限（平台 SPI X3-2）。
     */
    public static boolean selfReview(Long submittedBy, long reviewerId, boolean required) {
        return required && submittedBy != null && submittedBy == reviewerId;
    }

    /**
     * 审核产品提交（须待审核；开启“须另一人审核”时提交人不能自己通过）。驳回须写备注。通过时按提交类型得到结果产品：修改建议直接应用到目标产品；
     * 指定合并时绑定到已有的启用产品；否则按提交内容建产品（多变体按 sellerSku 对应）。新产品提交通过后把挂在该提交上的 offer 绑定到对应变体
     * （没有对应的绑第一个），来自发品协议的同时回写绑定结果。返回结果产品与已绑定的 offer。
     */
    @Transactional
    public ReviewResult review(ReviewSubmissionCommand cmd) {
        ProductSubmissionRow s = submission(cmd.submissionId());
        if (!SubmissionStatus.PENDING.name().equals(s.status)) {
            throw new BizException(ProductError.PRODUCT_ILLEGAL_STATE);
        }
        if (cmd.approve() && selfReview(s.submittedBy, cmd.reviewerId(), requireDifferentReviewer())) {
            throw new BizException(ProductError.PRODUCT_SELF_REVIEW);
        }
        if (!cmd.approve()) {
            ProductSupport.require(
                    !ProductSupport.blank(cmd.note()),
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.rejectNoteRequired"));
            transition(s, SubmissionStatus.REJECTED, cmd.note(), cmd.reviewerId(), null);
            support.submissionReviewed(s.id, s.sellerId, false, null, s.listingTaskId);
            return new ReviewResult(s.id, SubmissionStatus.REJECTED, null, List.of());
        }
        ProductRow result;
        // sellerSku → 变体：仅发品协议的多变体提交有（按 offer.sellerSku 绑定）；为空时全部绑定到 result（第一个变体）
        Map<String, ProductRow> bySku = Map.of();
        if (SubmissionType.EDIT_SUGGESTION.name().equals(s.submissionType)) {
            result = library.applyEdit(s.targetProductId, support.read(s.payload, MAP), cmd.reviewerId());
        } else if (cmd.mergeIntoProductId() != null) {
            // 重复产品合并：提交的产品已在库中，直接绑定到已有产品
            result = library.product(cmd.mergeIntoProductId());
            if (!ProductStatus.ACTIVE.name().equals(result.status)) {
                throw new BizException(
                        ProductError.PRODUCT_ILLEGAL_STATE,
                        MessageText.variant(ProductError.PRODUCT_ILLEGAL_STATE, "mergeTargetInactive"));
            }
        } else {
            SubmitProductCommand payload = support.read(s.payload, SubmitProductCommand.class);
            List<ProductRow> created = createFromSubmission(payload, cmd.reviewerId());
            result = created.getFirst();
            if (payload.variantSellerSkus() != null
                    && payload.variantSellerSkus().size() == created.size()) {
                bySku = new HashMap<>();
                for (int i = 0; i < created.size(); i++) {
                    bySku.put(payload.variantSellerSkus().get(i), created.get(i));
                }
            }
        }
        transition(s, SubmissionStatus.APPROVED, cmd.note(), cmd.reviewerId(), result.id);
        List<Long> bound = List.of();
        if (SubmissionType.NEW_PRODUCT.name().equals(s.submissionType)) {
            List<OfferRow> pending = offers.selectList(new QueryWrapper<OfferRow>()
                    .select("id", "seller_sku")
                    .eq("submission_id", s.id)
                    .isNull("product_id")
                    .orderByAsc("id"));
            Map<Long, ProductRow> targets = new LinkedHashMap<>();
            for (OfferRow o : pending) {
                targets.put(o.id, bySku.getOrDefault(o.sellerSku, result));
            }
            bound = shelf.bindApprovedProducts(targets);
            if (s.listingSubmissionNo != null && !bound.isEmpty()) {
                Map<Long, Long> offerToProduct = new LinkedHashMap<>();
                bound.forEach(id -> offerToProduct.put(id, targets.get(id).id));
                listingBinding.productsBound(s.listingSubmissionNo, offerToProduct);
            }
        }
        support.submissionReviewed(s.id, s.sellerId, true, result.id, s.listingTaskId);
        return new ReviewResult(s.id, SubmissionStatus.APPROVED, result.id, bound);
    }

    /** 建款与全部变体（来源 SELLER），按提交中的变体顺序返回。 */
    private List<ProductRow> createFromSubmission(SubmitProductCommand cmd, long reviewerId) {
        long familyId = library.saveFamily(new SaveFamilyCommand(
                null,
                null,
                cmd.categoryId(),
                cmd.brandId(),
                cmd.familyName(),
                null,
                cmd.variantAttrIds(),
                null,
                reviewerId));
        List<ProductRow> created = new ArrayList<>();
        for (SaveProductCommand v : cmd.variants()) {
            SaveProductCommand c = new SaveProductCommand(
                    null,
                    null,
                    null,
                    familyId,
                    v.type(),
                    v.gtin(),
                    v.brandId() != null ? v.brandId() : cmd.brandId(),
                    v.modelNumber(),
                    v.title(),
                    v.variantAttrs(),
                    v.attrs(),
                    v.mainImage(),
                    v.media(),
                    v.detailHtml(),
                    v.taxCode(),
                    v.weightLb(),
                    v.serviceSpec(),
                    v.compliance(),
                    v.shipRestriction(),
                    DataSource.SELLER,
                    v.bulletPoints(),
                    v.inTheBox(),
                    v.netContent(),
                    reviewerId);
            created.add(library.doSave(c, familyId));
        }
        return created;
    }

    private void transition(
            ProductSubmissionRow s, SubmissionStatus to, String note, Long reviewerId, Long resultProductId) {
        if (!SubmissionStatus.PENDING.name().equals(s.status)) {
            throw new BizException(ProductError.PRODUCT_ILLEGAL_STATE);
        }
        int n = submissions.update(
                null,
                new UpdateWrapper<ProductSubmissionRow>()
                        .eq("id", s.id)
                        .eq("version", s.version)
                        .set("status", to.name())
                        .set("review_note", note)
                        .set("reviewer_id", reviewerId)
                        .set("result_product_id", resultProductId)
                        .set("version", s.version + 1)
                        .set("updated_at", support.now()));
        if (n == 0) {
            throw new BizException(ProductError.PRODUCT_VERSION_CONFLICT);
        }
        s.status = to.name();
        s.version = s.version + 1;
    }

    private ProductSubmissionRow submission(long id) {
        ProductSubmissionRow s = submissions.selectById(id);
        if (s == null) {
            throw new BizException(ProductError.PRODUCT_SUBMISSION_NOT_FOUND);
        }
        return s;
    }
}
