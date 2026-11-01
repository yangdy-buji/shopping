package com.yuanyuan.product.application.listing;

import com.yuanyuan.product.api.ListingProtocolApi.ClientType;
import com.yuanyuan.product.domain.listing.ListingDocument;
import java.util.List;

/**
 * 把通过同步校验的发品文档转换为商品数据的模块内端口（由 offer / 产品提交子域实现；商品服务仍是商品数据唯一写入方）。
 *
 * <p>调用约定：
 * <ul>
 *   <li>在协议子域的本地事务内同步调用（与 listing_submission 落库同一事务）；实现抛异常则整个提交回滚，调用方收到错误。</li>
 *   <li>幂等：同一 submissionNo 只会成功调用一次（协议子域按 (sellerId, externalRef, revision) 去重）；实现仍应对 submissionNo 防重。</li>
 *   <li>不发布、不设价、不动库存；publishIntent 只写入 offer.publish_intent。</li>
 * </ul>
 */
public interface ListingConverter {

    /**
     * 先匹配后建品：按 GTIN，其次品牌 + 型号匹配产品库。
     * <ul>
     *   <li>命中的变体：创建或更新 offer 草稿（OfferSellerApi.saveOffer，publishNow = false，createdVia = OPEN_API / AGENT / IMPORT 按 clientType）；
     *       文档的产品内容与产品库不一致时另生成 EDIT_SUGGESTION 的 product_submission（editSuggestionId），不阻塞 offer。</li>
     *   <li>未命中的变体：合并为一个 NEW_PRODUCT 的 product_submission（listing_submission_no = submissionNo）+ 每个变体一个 DRAFT offer
     *       （关联 submission_id）。</li>
     *   <li>同一 sellerSku 已有 offer（此前版本生成的草稿，或 variants[].offerId 指定的）时更新它，不新建。</li>
     * </ul>
     *
     * @return 每个变体（按 sellerSku）对应的 offer 与匹配结果；fastTrackApproved = true 表示全部命中产品库且品牌在本商家已授权品牌清单中
     *     （快速通道），协议子域据此直接置 APPROVED
     */
    ConversionResult convert(ConversionRequest request);

    /** 提交被撤回（IN_REVIEW → WITHDRAWN）：撤回对应的 product_submission（若有）；offer 草稿保留。 */
    void withdraw(long sellerId, String submissionNo, Long productSubmissionId);

    /**
     * 发品提交审核通过（运营在提交记录中通过，或其新产品提交审核通过）：命中产品库、内容审核仍为 PENDING 的 offer 置 APPROVED
     * （之后按 publish_intent 自动上架）；已通过的不变。
     */
    void approve(long sellerId, String submissionNo, List<Long> offerIds, Long reviewerId);

    /** 运营驳回发品提交：同时驳回对应的 product_submission（若有，reviewNote 为问题摘要）；offer 草稿保留。 */
    void reject(long sellerId, String submissionNo, Long productSubmissionId, long reviewerId, String reviewNote);

    /**
     * @param document 规范化后的文档：GTIN 为 14 位、Specifications 中能对应属性编码的行已并入 attributes、成色缺省 NEW
     * @param brandId 品牌库命中时的品牌 id；未命中为空（新品牌，按 document.brand 名称处理）
     * @param publishIntent 文档 publish = true 且调用方持有 listing:publish
     * @param operatorId 站内提交时的员工；开放接口为空
     * @param rehostedImages 外部图片原地址 → 平台对象存储地址（提交事务前已转存）；产品媒体写平台地址
     */
    record ConversionRequest(
            String submissionNo,
            long sellerId,
            ClientType clientType,
            Long operatorId,
            Long listingTaskId,
            boolean publishIntent,
            Long brandId,
            ListingDocument document,
            java.util.Map<String, String> rehostedImages) {

        public ConversionRequest {
            rehostedImages = rehostedImages == null ? java.util.Map.of() : java.util.Map.copyOf(rehostedImages);
        }
    }

    /**
     * @param productSubmissionId 生成的 NEW_PRODUCT 产品提交；全部命中时为空
     */
    record ConversionResult(Long productSubmissionId, List<OfferLink> offers, boolean fastTrackApproved) {

        public ConversionResult {
            offers = List.copyOf(offers);
        }
    }

    /**
     * @param productId 命中产品库时的产品；NEW_PRODUCT 为空（审核通过后回填）
     * @param editSuggestionId 产品内容差异生成的 EDIT_SUGGESTION 产品提交，没有为空
     */
    record OfferLink(String sellerSku, long offerId, Long productId, MatchResult matchResult, Long editSuggestionId) {}

    enum MatchResult {
        MATCHED,
        NEW_PRODUCT
    }
}
