package com.yuanyuan.promotion.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 营销运营接口（营销“服务接口（Java）”PromotionAdminApi；调用方 web-admin“营销中心”，写操作由 web-admin 与 AuditApi 同一事务记审计；二期商家端复用，带 sellerId）。
 * 赔付券 issueCompensationCoupon / voidCoupon 另由客服域调用（总纲 §3“客服 → 营销”）。迭代 3 新增，实现随切片 2。
 */
public interface PromotionAdminApi {

    /** 新建或修改草稿（满减、包邮、买赠）；幂等键 requestId；bearer = PLATFORM 时 budget 必填（PROMO_BUDGET_REQUIRED）；买赠校验赠品池有生效原价。 */
    Long savePromotion(PromotionUpsertCommand command);

    /** 上线 / 暂停 / 结束；发 PromotionChanged。非法迁移抛 PROMO_STATUS_INVALID。 */
    void changePromotionStatus(Long sellerId, Long promotionId, PromotionStatus target, Long operatorId);

    PromotionView getPromotion(Long sellerId, Long promotionId);

    PageResult<PromotionView> listPromotions(PromotionQuery query, PageQuery page);

    /** 券模板（含运费券 SHIPPING_OFF）；规则同 savePromotion。 */
    Long saveTemplate(CouponTemplateUpsertCommand command);

    void changeTemplateStatus(Long sellerId, Long templateId, TemplateStatus target, Long operatorId);

    CouponTemplateView getTemplate(Long sellerId, Long templateId);

    PageResult<CouponTemplateView> listTemplates(TemplateQuery query, PageQuery page);

    /** 批量发券（按人群、名单、文件或客服单张补发）；幂等键 batchNo；异步执行，返回批次状态。 */
    IssueBatchView issue(IssueCommand command);

    IssueBatchView getIssueBatch(Long sellerId, String batchNo);

    /**
     * 客服赔付单发放赔付券：purpose = COMPENSATION 的模板、面额 = 赔付金额、无门槛、全场、默认 365 天；不占营销预算；幂等键 compensationNo；
     * 发 CouponIssued（source = COMPENSATION）。
     */
    BuyerCouponApi.CouponView issueCompensationCoupon(CompensationCouponCommand command);

    /** 生成一次性码或创建通用码；幂等键 batchNo。 */
    CodeBatchView generateCodes(GenerateCodesCommand command);

    void disableCode(Long sellerId, Long codeId, Long operatorId);

    /** 作废券（含赔付券改人工打款）：已使用或锁定中抛 PROMO_COUPON_STATE；幂等。 */
    void voidCoupon(Long sellerId, Long couponId, String reason, Long operatorId);

    PromotionStatsView stats(StatsQuery query);

    // ---- 迭代 3 切片 2 追加（变更 iteration-3 #70）：营销中心的优惠码列表、批次下载与券查询 ----

    /** 模板下的优惠码（运营查看与一键停用）。 */
    PageResult<PromoCodeView> listCodes(Long sellerId, Long templateId, PageQuery page);

    /** 一次性码批次的全部码面（CodeBatchView.downloadUrl 指向的 CSV 下载由 web-admin 用它生成）。 */
    List<String> listBatchCodes(Long sellerId, String batchNo);

    /** 按买家或模板查券（客服补发核对、作废入口）。 */
    PageResult<BuyerCouponApi.CouponView> listCoupons(Long sellerId, Long buyerId, Long templateId, PageQuery page);

    /** @param status ACTIVE / DISABLED / EXHAUSTED */
    record PromoCodeView(
            Long id,
            Long templateId,
            String code,
            CodeKind kind,
            String batchNo,
            Integer maxRedemptions,
            int redeemedCount,
            Money budget,
            Money usedAmount,
            String status) {}

    record PromotionUpsertCommand(
            String requestId,
            Long id,
            Long sellerId,
            PromotionType type,
            String name,
            ScopeRule scope,
            ThresholdRules thresholdRules,
            FreeShippingRule freeShippingRule,
            GiftRule giftRule,
            boolean includeSalePrice,
            boolean exclusive,
            Integer giftQuota,
            String termsVersion,
            Instant startAt,
            Instant endAt,
            Money budget,
            Bearer bearer,
            Long operatorId) {}

    record PromotionView(
            Long id,
            Long sellerId,
            PromotionType type,
            String name,
            ScopeRule scope,
            ThresholdRules thresholdRules,
            FreeShippingRule freeShippingRule,
            GiftRule giftRule,
            boolean includeSalePrice,
            boolean exclusive,
            Integer giftQuota,
            Integer giftUsed,
            String termsVersion,
            Instant startAt,
            Instant endAt,
            Money budget,
            Money budgetUsed,
            Bearer bearer,
            PromotionStatus status,
            int version) {}

    record PromotionQuery(Long sellerId, PromotionType type, PromotionStatus status, String keyword) {}

    /**
     * @param returnOnRefund 整单全额退款时券可返还
     * @param crossSeller 平台券：所有商家的商品都能用；须平台出资（按商家货款足额补给商家），不支持运费券
     */
    record CouponTemplateUpsertCommand(
            String requestId,
            Long id,
            Long sellerId,
            String name,
            CouponType type,
            CouponPurpose purpose,
            Money faceValue,
            BigDecimal percentOff,
            Money maxDiscount,
            Money threshold,
            ScopeRule scope,
            CouponValidity validity,
            Integer totalQuantity,
            int perUserLimit,
            Distribution distribution,
            AudienceRule audience,
            boolean stackWithThreshold,
            boolean returnOnRefund,
            Money budget,
            String termsVersion,
            Bearer bearer,
            Long operatorId,
            boolean crossSeller) {

        /** 旧签名：只用在券所属卖家的商品上（iteration-5 #1067 追加 crossSeller）。 */
        public CouponTemplateUpsertCommand(
                String requestId,
                Long id,
                Long sellerId,
                String name,
                CouponType type,
                CouponPurpose purpose,
                Money faceValue,
                BigDecimal percentOff,
                Money maxDiscount,
                Money threshold,
                ScopeRule scope,
                CouponValidity validity,
                Integer totalQuantity,
                int perUserLimit,
                Distribution distribution,
                AudienceRule audience,
                boolean stackWithThreshold,
                boolean returnOnRefund,
                Money budget,
                String termsVersion,
                Bearer bearer,
                Long operatorId) {
            this(
                    requestId,
                    id,
                    sellerId,
                    name,
                    type,
                    purpose,
                    faceValue,
                    percentOff,
                    maxDiscount,
                    threshold,
                    scope,
                    validity,
                    totalQuantity,
                    perUserLimit,
                    distribution,
                    audience,
                    stackWithThreshold,
                    returnOnRefund,
                    budget,
                    termsVersion,
                    bearer,
                    operatorId,
                    false);
        }
    }

    record CouponTemplateView(
            Long id,
            Long sellerId,
            String name,
            CouponType type,
            CouponPurpose purpose,
            Money faceValue,
            BigDecimal percentOff,
            Money maxDiscount,
            Money threshold,
            ScopeRule scope,
            CouponValidity validity,
            Integer totalQuantity,
            int issuedCount,
            int perUserLimit,
            Distribution distribution,
            AudienceRule audience,
            boolean stackWithThreshold,
            boolean returnOnRefund,
            Money budget,
            Money usedAmount,
            String termsVersion,
            Bearer bearer,
            TemplateStatus status,
            int version,
            boolean crossSeller) {

        /** 旧签名：只用在券所属卖家的商品上（iteration-5 #1067 追加 crossSeller）。 */
        public CouponTemplateView(
                Long id,
                Long sellerId,
                String name,
                CouponType type,
                CouponPurpose purpose,
                Money faceValue,
                BigDecimal percentOff,
                Money maxDiscount,
                Money threshold,
                ScopeRule scope,
                CouponValidity validity,
                Integer totalQuantity,
                int issuedCount,
                int perUserLimit,
                Distribution distribution,
                AudienceRule audience,
                boolean stackWithThreshold,
                boolean returnOnRefund,
                Money budget,
                Money usedAmount,
                String termsVersion,
                Bearer bearer,
                TemplateStatus status,
                int version) {
            this(
                    id,
                    sellerId,
                    name,
                    type,
                    purpose,
                    faceValue,
                    percentOff,
                    maxDiscount,
                    threshold,
                    scope,
                    validity,
                    totalQuantity,
                    issuedCount,
                    perUserLimit,
                    distribution,
                    audience,
                    stackWithThreshold,
                    returnOnRefund,
                    budget,
                    usedAmount,
                    termsVersion,
                    bearer,
                    status,
                    version,
                    false);
        }
    }

    record TemplateQuery(
            Long sellerId, CouponType type, Distribution distribution, TemplateStatus status, String keyword) {}

    /** 上传文件发券的名单 CSV 对象 key 前缀（web-admin 签发预签名 PUT 用，变更 iteration-4 #385）。 */
    String ISSUE_FILE_PREFIX = "promotion/issue-list/";

    /** 名单 CSV 最大字节数。 */
    long ISSUE_FILE_MAX_BYTES = 1024L * 1024;

    /**
     * 发券对象。UploadedFile：名单 CSV（每行第一列为买家 id，首行可为表头）已经预签名 PUT 上传到 ISSUE_FILE_PREFIX 下，
     * 发券时读取解析，与 BuyerList 同一上限（1 万）；Segment（人群）一期不支持，二期随人群服务。
     */
    sealed interface IssueTarget {
        record Segment(String segmentCode) implements IssueTarget {}

        record BuyerList(List<Long> buyerIds) implements IssueTarget {}

        record UploadedFile(String fileKey) implements IssueTarget {}

        /** 客服补发营销券，关联客服工单号。 */
        record Single(Long buyerId, String caseNo) implements IssueTarget {}
    }

    record IssueCommand(
            String batchNo,
            Long sellerId,
            Long templateId,
            IssueTarget target,
            boolean notifyByEmail,
            Long operatorId) {}

    /** @param status PENDING / RUNNING / DONE / FAILED */
    record IssueBatchView(String batchNo, int planned, int issued, int skipped, String status) {}

    /** @param templateId 为空用默认赔付券模板；validDays 默认 365 */
    record CompensationCouponCommand(
            String compensationNo, Long buyerId, Money amount, Long templateId, int validDays) {}

    /**
     * @param publicCode PUBLIC 码的码面（ONE_TIME 为空）
     * @param count ONE_TIME 生成数量
     */
    record GenerateCodesCommand(
            String batchNo,
            Long sellerId,
            Long templateId,
            CodeKind kind,
            String publicCode,
            Integer count,
            Integer maxRedemptions,
            Money budget,
            Long operatorId) {}

    /** @param downloadUrl 24 小时有效 */
    record CodeBatchView(String batchNo, int count, String downloadUrl) {}

    /** @param refType PROMOTION / COUPON_TEMPLATE / PROMO_CODE */
    record StatsQuery(Long sellerId, String refType, Long refId, LocalDate from, LocalDate to) {}

    record PromotionStatsView(
            long ordersUsed,
            Money discountTotal,
            Money netDiscount,
            Money gmv,
            Money avgOrderValue,
            BigDecimal refundRate,
            int issued,
            int used,
            Money budgetUsed,
            int giftSetsUsed,
            int giftsReturned,
            Money giftDeducted) {}
}
