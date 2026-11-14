package com.yuanyuan.product.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.util.List;
import java.util.Map;

/** 管理后台商家视角（web-admin 固定 sellerId = 1）：先匹配、后建品（商品领域页“服务接口”ProductSubmissionApi）。 */
public interface ProductSubmissionApi {

    /** 先匹配：GTIN 精确匹配，否则品牌 + 型号 + 关键属性模糊匹配，返回候选及匹配度（按 score 降序，最多 20 条）。 */
    List<ProductMatchView> matchProducts(long sellerId, ProductMatchQuery query);

    /** 生成 PENDING 的 product_submission；幂等键 cmd.requestId。 */
    long submitNewProduct(long sellerId, SubmitProductCommand cmd);

    long suggestEdit(long sellerId, SuggestEditCommand cmd);

    void withdraw(long sellerId, long submissionId);

    PageResult<CatalogAdminApi.SubmissionView> mySubmissions(long sellerId, SubmissionStatus status, PageQuery page);

    /**
     * 新产品：款与变体草稿（variants 中的 familyId 忽略）。
     *
     * <p>审核通过时关联 offer 的绑定：variantSellerSkus 为空（表单发品一次提交一个在售变体）→ 全部绑定到第一个变体；
     * 非空（发品协议的多变体提交）→ 按 offer.sellerSku 绑定到同位置的变体。
     *
     * @param listingSubmissionNo 发品协议提交单号（写入 product_submission.listing_submission_no）；表单发品为空
     * @param variantSellerSkus 与 variants 一一对应的 sellerSku；为空表示不区分（绑定到第一个变体）
     */
    record SubmitProductCommand(
            String requestId,
            long categoryId,
            Long brandId,
            String familyName,
            List<Long> variantAttrIds,
            List<CatalogAdminApi.SaveProductCommand> variants,
            List<String> evidenceUrls,
            Long listingTaskId,
            String listingSubmissionNo,
            List<String> variantSellerSkus,
            Long submittedBy) {

        /** 发品协议等非员工提交：没有提交人（变更 iteration-5 #778）。 */
        public SubmitProductCommand(
                String requestId,
                long categoryId,
                Long brandId,
                String familyName,
                List<Long> variantAttrIds,
                List<CatalogAdminApi.SaveProductCommand> variants,
                List<String> evidenceUrls,
                Long listingTaskId,
                String listingSubmissionNo,
                List<String> variantSellerSkus) {
            this(
                    requestId,
                    categoryId,
                    brandId,
                    familyName,
                    variantAttrIds,
                    variants,
                    evidenceUrls,
                    listingTaskId,
                    listingSubmissionNo,
                    variantSellerSkus,
                    null);
        }
    }

    /** fields 支持 title、modelNumber、mainImage、bulletPoints、inTheBox、detailHtml、weightLb、taxCode。 */
    /** @param submittedBy 后台员工提交时为员工账号，开启“审核须另一人”时提交人不能审核通过（变更 iteration-5 #778） */
    record SuggestEditCommand(
            String requestId, long productId, Map<String, Object> fields, List<String> evidenceUrls, Long submittedBy) {

        public SuggestEditCommand(
                String requestId, long productId, Map<String, Object> fields, List<String> evidenceUrls) {
            this(requestId, productId, fields, evidenceUrls, null);
        }
    }

    record ProductMatchQuery(
            String gtin, Long brandId, String modelNumber, Long categoryId, List<AttrValue> keyAttrs, String keyword) {}

    /**
     * @param score 0–1 的匹配度（BigDecimal 两位小数；设计为 double，按“金额与数量禁止浮点”的 ArchUnit 规则改为 BigDecimal）
     * @param matchedBy GTIN / MODEL / FUZZY
     */
    record ProductMatchView(
            long productId,
            long familyId,
            String title,
            String gtin,
            String mainImage,
            List<VariantAttr> variantAttrs,
            java.math.BigDecimal score,
            String matchedBy,
            boolean alreadyHasMyOffer,
            ProductStatus status) {}
}
