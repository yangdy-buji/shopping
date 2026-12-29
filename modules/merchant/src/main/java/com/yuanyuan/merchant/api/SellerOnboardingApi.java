package com.yuanyuan.merchant.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.model.CooperationMode;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** 商家入驻（邀请制，变更 iteration-5 #1065）：平台邀请 → 商家填资料 → 平台审核 → 开店；通过后改资料再走一次审核。 */
public interface SellerOnboardingApi {

    /** 资质材料的对象前缀（私有，只能经签名地址查看）。 */
    static String documentPrefix(long sellerId) {
        return "seller-docs/" + sellerId + "/";
    }

    // ---- 商家侧：sellerId 只取会话 ----

    /** 最近一次提交的资料；还没提交过为空。收款账号只给后四位。 */
    Optional<ApplicationView> latest(long sellerId);

    ApplicationView submit(long sellerId, long staffId, SellerProfile profile);

    // ---- 平台侧 ----

    /** 建商家（ONBOARDING）与店长账号；邀请邮件由调用方发。 */
    SellerDetail invite(String sellerName, CooperationMode mode, String ownerEmail, String ownerName);

    PageResult<SellerSummary> sellers(SellerFilter filter, PageQuery page);

    SellerDetail seller(long sellerId);

    /** 通过后按资料更新商家；首次通过时开店并转为 ACTIVE。退回必须写原因。 */
    ApplicationView review(long applicationId, boolean approved, String note, long operatorId);

    /** 收款账户明文：线下打款时用，调用方要记审计。取最近一次通过的资料；没有为空。 */
    Optional<SellerPayout> approvedPayout(long sellerId);

    /** 某次申请的收款账户明文（审核时核对）。 */
    SellerPayout applicationPayout(long applicationId);

    /** 暂停、恢复经营；取消还没通过审核的邀请（CLOSED，邮箱可再次使用）。 */
    SellerDetail changeStatus(long sellerId, String status);

    /** @param status 空为全部；@param pendingOnly 只看有资料待审核的 */
    record SellerFilter(String status, String keyword, boolean pendingOnly) {}

    /** @param pendingApplicationId 待审核的申请，没有为空 */
    record SellerSummary(
            long sellerId,
            String name,
            String legalName,
            CooperationMode cooperationMode,
            String status,
            Long pendingApplicationId,
            Instant createdAt) {}

    record SellerDetail(
            SellerSummary seller, List<ApplicationView> applications, List<SellerAccountApi.StaffView> staff) {}

    /**
     * @param businessType COMPANY / INDIVIDUAL
     * @param registrationNo 统一社会信用代码或 EIN；美国个人经营者可空
     * @param payout 查看时账号只有后四位
     */
    record SellerProfile(
            String businessType,
            String legalName,
            String shopName,
            String registrationNo,
            String categories,
            String contactName,
            String contactPhone,
            SellerAddress businessAddress,
            SellerAddress returnAddress,
            SellerPayout payout,
            List<SellerDocument> documents) {

        @Override
        public String toString() {
            return "SellerProfile[businessType=" + businessType + "]";
        }
    }

    /** @param region 省或州；@param country 两位国家代码 */
    record SellerAddress(
            String contactName,
            String phone,
            String line1,
            String line2,
            String city,
            String region,
            String postalCode,
            String country) {

        @Override
        public String toString() {
            return "SellerAddress[country=" + country + "]";
        }
    }

    /** @param bankCode 开户支行或 routing number */
    record SellerPayout(String accountHolder, String bankName, String bankCode, String accountNo) {

        public SellerPayout masked() {
            String no = accountNo == null ? "" : accountNo;
            return new SellerPayout(
                    accountHolder, bankName, bankCode, "****" + no.substring(Math.max(0, no.length() - 4)));
        }

        @Override
        public String toString() {
            return "SellerPayout[]";
        }
    }

    /** @param type BUSINESS_LICENSE / ID_DOCUMENT / BRAND_AUTHORIZATION / INDUSTRY_LICENSE / TAX_FORM / OTHER */
    record SellerDocument(String type, String key, String fileName) {}

    /** @param kind ONBOARDING / CHANGE；@param status SUBMITTED / APPROVED / REJECTED */
    record ApplicationView(
            long applicationId,
            long sellerId,
            String kind,
            String status,
            SellerProfile profile,
            Instant submittedAt,
            Instant reviewedAt,
            Long reviewedBy,
            String reviewNote) {}
}
