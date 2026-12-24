package com.yuanyuan.product.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.model.FulfillmentType;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 管理后台运营视角（web-admin）：类目、属性、品牌、前台类目、产品库、审核与封禁（商品领域页“服务接口”CatalogAdminApi）。
 * 召回 openRecall 按计划在迭代 5 实现。写操作的审计由 web-admin 与本接口在同一事务内记录。
 */
public interface CatalogAdminApi {

    /** 已挂产品的类目不能删除，也不能改为非叶子（新增子类目即变为非叶子）。 */
    long saveCategory(SaveCategoryCommand cmd);

    void disableCategory(long categoryId);

    /** 删除没有商品、没有子类目的类目（变更 iteration-5 #1054）；其下没有产品的空款一并删除，前台类目的绑定随之解除。 */
    void deleteCategory(long categoryId);

    long saveAttribute(SaveAttributeCommand cmd);

    /** 只能给叶子类目设置；整体替换，只约束新建和后续编辑。 */
    void saveCategoryTemplate(long categoryId, List<CategoryAttrItem> items);

    long saveBrand(SaveBrandCommand cmd);

    long saveFrontendCategory(SaveFrontendCategoryCommand cmd);

    void bindFrontendCategory(long frontendCategoryId, List<Long> leafCategoryIds);

    /** 删除没有子类目、绑定的后台类目下没有商品的前台类目（物理删除，没有历史数据引用它）。 */
    void deleteFrontendCategory(long frontendCategoryId);

    long saveFamily(SaveFamilyCommand cmd);

    /** 运营直接建品（创建即 ACTIVE）或编辑；幂等键 cmd.requestId；version 乐观锁。 */
    SaveProductResult saveProduct(SaveProductCommand cmd);

    /** 停产：不能新建 offer，在售 offer 自动下架。 */
    void retireProduct(long productId, String reason, long operatorId);

    /**
     * 删除产品及其未在售的 offer（逻辑删除，变更 iteration-5 #1054）；款下没有其他产品时款一并删除。在售、封禁、B2B 站点使用的不能删。
     */
    void deleteProduct(long productId, long operatorId);

    /** 召回或违规：全部 offer 强制封禁（BANNED）。 */
    void blockProduct(long productId, String reason, long operatorId);

    void reviewBrandAuthorization(long authId, boolean approve, String note, long reviewerId);

    /** 内容审核：通过后若 publish_intent 且前置条件满足则自动上架。 */
    void reviewOfferContent(long offerId, boolean approve, String note, long reviewerId);

    PageResult<SubmissionView> listSubmissions(SubmissionQuery q, PageQuery page);

    /** 通过：NEW_PRODUCT 建款与产品（或合并到 mergeIntoProductId），同一事务回填关联 offer 并置 APPROVED；EDIT_SUGGESTION 应用修改。 */
    ReviewResult reviewSubmission(ReviewSubmissionCommand cmd);

    /** 也由客服域在投诉、举报与侵权通知处置时调用（reason 如 IP_NOTICE:CS2611030001）。 */
    BatchResult banOffers(List<Long> offerIds, String reason, long operatorId);

    BatchResult unbanOffers(List<Long> offerIds, long operatorId);

    PageResult<OfferListItemView> searchAllOffers(OfferQuery query, PageQuery page);

    // ---------- 查询（管理后台页面用；设计未列出，实现补充） ----------

    List<CategoryNode> getCategoryTree();

    List<AttributeView> listAttributes();

    List<BrandView> listBrands();

    List<FrontendCategoryAdminNode> getFrontendCategoryTreeForAdmin();

    PageResult<FamilyView> searchFamilies(FamilyQuery query, PageQuery page);

    FamilyView getFamily(long familyId);

    PageResult<ProductSummaryView> searchProducts(ProductQuery query, PageQuery page);

    ProductAdminView getProduct(long productId);

    SubmissionView getSubmission(long submissionId);

    PageResult<BrandAuthorizationView> listBrandAuthorizations(BrandAuthStatus status, PageQuery page);

    // ---------- 命令与视图 ----------

    record SaveCategoryCommand(
            Long categoryId,
            long parentId,
            String name,
            int sort,
            String taxCode,
            ReturnPolicy defaultReturnPolicy,
            Integer defaultHandlingDays,
            List<String> complianceFlags,
            ShipRestriction shipRestriction,
            RestrictedType restrictedType) {}

    record SaveAttributeCommand(
            Long attributeId,
            String code,
            String name,
            AttributeType type,
            InputType inputType,
            String unit,
            List<String> values) {}

    record CategoryAttrItem(long attributeId, boolean required, boolean searchable, int sort) {}

    record SaveBrandCommand(Long brandId, String name, String logo, boolean enabled) {}

    record SaveFrontendCategoryCommand(
            Long frontendCategoryId, long parentId, String name, String icon, int sort, boolean enabled) {}

    record SaveFamilyCommand(
            Long familyId,
            Integer version,
            long categoryId,
            Long brandId,
            String name,
            String modelSeries,
            List<Long> variantAttrIds,
            List<AttrValue> commonAttrs,
            long operatorId) {}

    /**
     * @param operatorId 写 product_version 快照用（设计未列出，实现补充）
     * @param bulletPoints 卖点 3–6 条（可空）
     */
    record SaveProductCommand(
            String requestId,
            Long productId,
            Integer version,
            long familyId,
            ProductType type,
            String gtin,
            Long brandId,
            String modelNumber,
            String title,
            List<VariantAttr> variantAttrs,
            List<AttrValue> attrs,
            String mainImage,
            List<MediaInput> media,
            String detailHtml,
            String taxCode,
            BigDecimal weightLb,
            ServiceSpec serviceSpec,
            Compliance compliance,
            ShipRestriction shipRestriction,
            DataSource source,
            List<String> bulletPoints,
            List<String> inTheBox,
            NetContent netContent,
            long operatorId) {}

    record SaveProductResult(long productId, int version, List<ValidationIssue> issues) {}

    record ReviewSubmissionCommand(
            long submissionId, boolean approve, String note, Long mergeIntoProductId, long reviewerId) {}

    /** @param boundOfferIds 本次审核回填 product_id 的 offer */
    record ReviewResult(long submissionId, SubmissionStatus status, Long productId, List<Long> boundOfferIds) {}

    record SubmissionQuery(SubmissionStatus status, SubmissionType type, Long sellerId) {}

    /**
     * @param payload NEW_PRODUCT 时为提交的款与变体草稿，EDIT_SUGGESTION 时为字段修改（JSON 字符串，原样展示）
     */
    record SubmissionView(
            long submissionId,
            long sellerId,
            SubmissionType type,
            Long targetProductId,
            String payload,
            List<String> evidenceUrls,
            SubmissionStatus status,
            String reviewNote,
            Long resultProductId,
            Long listingTaskId,
            List<Long> offerIds,
            Instant createdAt,
            Instant updatedAt) {}

    record OfferQuery(
            OfferStatus status,
            ContentReviewStatus contentReviewStatus,
            Long productId,
            Long categoryId,
            String keyword,
            Long sellerId,
            String tagCode) {

        public OfferQuery(
                OfferStatus status,
                ContentReviewStatus contentReviewStatus,
                Long productId,
                Long categoryId,
                String keyword,
                Long sellerId) {
            this(status, contentReviewStatus, productId, categoryId, keyword, sellerId, null);
        }
    }

    record OfferListItemView(
            long offerId,
            long sellerId,
            Long productId,
            Long submissionId,
            String sellerSku,
            String title,
            String mainImage,
            OfferStatus status,
            ContentReviewStatus contentReviewStatus,
            String contentReviewNote,
            boolean publishIntent,
            boolean giftOnly,
            FulfillmentType fulfillmentType,
            String banReason,
            Instant onShelfAt,
            Instant updatedAt,
            int version,
            Long familyId,
            String familyName) {

        /** 后台验收 D4 之前的构造器（不带款）。 */
        public OfferListItemView(
                long offerId,
                long sellerId,
                Long productId,
                Long submissionId,
                String sellerSku,
                String title,
                String mainImage,
                OfferStatus status,
                ContentReviewStatus contentReviewStatus,
                String contentReviewNote,
                boolean publishIntent,
                boolean giftOnly,
                FulfillmentType fulfillmentType,
                String banReason,
                Instant onShelfAt,
                Instant updatedAt,
                int version) {
            this(
                    offerId,
                    sellerId,
                    productId,
                    submissionId,
                    sellerSku,
                    title,
                    mainImage,
                    status,
                    contentReviewStatus,
                    contentReviewNote,
                    publishIntent,
                    giftOnly,
                    fulfillmentType,
                    banReason,
                    onShelfAt,
                    updatedAt,
                    version,
                    null,
                    null);
        }
    }

    record CategoryNode(
            long categoryId,
            long parentId,
            int level,
            String path,
            String name,
            boolean leaf,
            int sort,
            String status,
            String taxCode,
            ReturnPolicy defaultReturnPolicy,
            Integer defaultHandlingDays,
            List<String> complianceFlags,
            ShipRestriction shipRestriction,
            RestrictedType restrictedType,
            List<CategoryNode> children) {}

    record AttributeView(
            long attributeId,
            String code,
            String name,
            AttributeType type,
            InputType inputType,
            String unit,
            List<AttributeValueView> values) {}

    record AttributeValueView(long valueId, String value, int sort) {}

    record BrandView(long brandId, String name, String logo, String status) {}

    record FrontendCategoryAdminNode(
            long frontendCategoryId,
            long parentId,
            String name,
            String icon,
            int sort,
            String status,
            List<Long> categoryIds,
            List<FrontendCategoryAdminNode> children) {}

    record FamilyQuery(Long categoryId, Long brandId, String keyword) {}

    record FamilyView(
            long familyId,
            long categoryId,
            Long brandId,
            String brandName,
            String name,
            String modelSeries,
            String slug,
            List<Long> variantAttrIds,
            List<AttrValue> commonAttrs,
            FamilyStatus status,
            int version,
            int productCount) {}

    record ProductQuery(Long familyId, Long categoryId, Long brandId, ProductStatus status, String keyword) {}

    record ProductSummaryView(
            long productId,
            long familyId,
            long categoryId,
            String title,
            String gtin,
            Long brandId,
            String modelNumber,
            String mainImage,
            List<VariantAttr> variantAttrs,
            ProductType type,
            ProductStatus status,
            int version) {}

    record ProductAdminView(
            long productId,
            long familyId,
            long categoryId,
            ProductType type,
            String gtin,
            Long brandId,
            String modelNumber,
            String title,
            List<VariantAttr> variantAttrs,
            List<AttrValue> attrs,
            String mainImage,
            List<MediaView> media,
            String detailHtml,
            String taxCode,
            BigDecimal weightLb,
            ServiceSpec serviceSpec,
            Compliance compliance,
            ShipRestriction shipRestriction,
            List<String> bulletPoints,
            List<String> inTheBox,
            NetContent netContent,
            String slug,
            ProductStatus status,
            String statusReason,
            DataSource dataSource,
            int version) {}

    record BrandAuthorizationView(
            long authId,
            long sellerId,
            long brandId,
            String brandName,
            String authType,
            List<String> evidence,
            LocalDate validTo,
            BrandAuthStatus status,
            String reviewNote,
            Instant createdAt) {}
}
