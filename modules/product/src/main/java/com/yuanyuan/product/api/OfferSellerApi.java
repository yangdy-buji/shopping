package com.yuanyuan.product.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 商家：商家商品（商品领域页“服务接口”OfferSellerApi）。一期由 web-admin 以 sellerId = 1 调用。
 * 定时上下架 scheduleShelf 与服务搭配 bindServices / listApplicableServices 按计划不在本迭代。
 */
public interface OfferSellerApi {

    CategoryTemplateView getCategoryTemplate(long categoryId);

    /**
     * 新建或编辑 offer：productId 为匹配到的产品，或用 submissionId 关联待审核产品；version 乐观锁；幂等键 cmd.requestId。
     * 命中产品库且品牌在已授权清单中走快速通道（内容审核直接 APPROVED），否则 PENDING。
     */
    SaveOfferResult saveOffer(long sellerId, SaveOfferCommand cmd);

    /** 逐个判定上架前置条件（与 getOfferForEdit 展示的原因同一判定），不满足的进 failed（原因码以逗号分隔）。 */
    BatchResult onShelf(long sellerId, List<Long> offerIds);

    /** 整体替换主商品 offer 的搭配服务（迭代 6 切片 6A）。主 offer 须平台配送实物；服务 offer 须同卖家、SERVICE_APPOINTMENT。 */
    void saveOfferServices(long sellerId, long offerId, List<OfferServiceBinding> bindings);

    /** 主商品 offer 的搭配服务（含下架的服务，供编辑页）。 */
    default List<OfferServiceBinding> listOfferServices(long sellerId, long offerId) {
        return List.of();
    }

    /** @param mode INCLUDED / OPTIONAL */
    record OfferServiceBinding(
            long serviceOfferId, String mode, String exclusiveGroup, boolean requiresOnSite, int sortOrder) {}

    BatchResult offShelf(long sellerId, List<Long> offerIds, String reason);

    /**
     * 删除 offer（逻辑删除，变更 iteration-5 #1054）：逐个判定，在售、封禁、待审核的进 failed。产品没有其他 offer 且不供 B2B 站点使用时，
     * 产品（以及没有其他产品的款）一并删除。历史订单与售后仍按 id 读到原数据。
     */
    BatchResult deleteOffers(long sellerId, List<Long> offerIds, long operatorId);

    /**
     * 只改“不可搜索”“隐藏价格”两个能力位（变更 iteration-5 #338；不可加购、不可售随 #22 标签与扩展属性）。按 version 条件更新；发 OfferChanged，搜索重建该产品文档。
     *
     * @throws com.yuanyuan.common.BizException PRODUCT_OFFER_NOT_FOUND、PRODUCT_VERSION_CONFLICT
     */
    int updateCapabilities(long sellerId, UpdateCapabilitiesCommand cmd);

    record UpdateCapabilitiesCommand(long offerId, boolean notSearchable, boolean priceHidden, int expectedVersion) {}

    long saveWarrantyTerms(long sellerId, SaveWarrantyTermsCommand cmd);

    List<WarrantyView> listWarrantyTerms(long sellerId);

    PageResult<CatalogAdminApi.OfferListItemView> listOffers(
            long sellerId, CatalogAdminApi.OfferQuery query, PageQuery page);

    OfferEditView getOfferForEdit(long sellerId, long offerId);

    /** 提交品牌授权材料（PENDING，运营在“商品审核”审核）；设计未列出提交入口，实现补充。 */
    long submitBrandAuthorization(long sellerId, SubmitBrandAuthorizationCommand cmd);

    /**
     * @param publishNow 产品已存在时保存后立即上架（前置条件不满足时保存成功、不上架，原因见 issues）
     * @param publishIntent 前置条件满足后由商品模块自动上架（待审核产品通过、设价、入库后）
     * @param deliveryModes 仅实物：PLATFORM / SELLER，为空按商家默认（自营 PLATFORM）
     */
    record SaveOfferCommand(
            String requestId,
            Long offerId,
            Integer version,
            Long productId,
            Long submissionId,
            String sellerSku,
            ItemCondition condition,
            SaleMode saleMode,
            FulfillmentType fulfillmentType,
            Map<String, Object> fulfillmentConfig,
            List<DeliveryBy> deliveryModes,
            Long freightTemplateId,
            Integer handlingDays,
            Long warrantyTermsId,
            ReturnPolicy returnPolicy,
            boolean giftOnly,
            String titleSuffix,
            CreatedVia createdVia,
            boolean publishNow,
            boolean publishIntent) {}

    record SaveOfferResult(long offerId, int version, List<ValidationIssue> issues, boolean onShelf) {}

    record SaveWarrantyTermsCommand(Long termsId, String name, int durationDays, String coverage, boolean enabled) {}

    /** @param evidence 授权书、进货发票等文件的对象存储地址 */
    record SubmitBrandAuthorizationCommand(long brandId, String authType, List<String> evidence, LocalDate validTo) {}

    record CategoryTemplateView(
            long categoryId,
            String categoryPath,
            boolean leaf,
            RestrictedType restrictedType,
            List<TemplateAttr> attributes) {}

    record TemplateAttr(
            long attributeId,
            String code,
            String name,
            AttributeType type,
            InputType inputType,
            String unit,
            boolean required,
            boolean searchable,
            int sort,
            List<CatalogAdminApi.AttributeValueView> values) {}

    /**
     * 编辑页数据；blockers 为当前上架前置条件未满足的原因（为空即可上架）。
     *
     * @param product 已绑定产品时的摘要；待审核时为空
     */
    record OfferEditView(
            long offerId,
            long sellerId,
            long shopId,
            Long productId,
            Long familyId,
            Long submissionId,
            String sellerSku,
            ItemCondition condition,
            SaleMode saleMode,
            FulfillmentType fulfillmentType,
            Map<String, Object> fulfillmentConfig,
            List<DeliveryBy> deliveryModes,
            Long freightTemplateId,
            Integer handlingDays,
            Long warrantyTermsId,
            ReturnPolicy returnPolicy,
            boolean giftOnly,
            String titleSuffix,
            OfferStatus status,
            String banReason,
            ContentReviewStatus contentReviewStatus,
            String contentReviewNote,
            boolean publishIntent,
            CreatedVia createdVia,
            Instant onShelfAt,
            int version,
            CatalogAdminApi.ProductSummaryView product,
            List<ShelfBlocker> blockers,
            boolean notSearchable,
            boolean priceHidden) {}
}
