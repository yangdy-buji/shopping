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

    /** 商家确认资料没有变化，开始下一轮复核期；因逾期被暂停的同时恢复经营，商品由商家自己重新上架（#1069）。 */
    ProfileReview confirmProfile(long sellerId);

    /** 资料复核的到期情况；还没通过审核的为空。 */
    Optional<ProfileReview> profileReview(long sellerId);

    /** 向买家公示的商家信息，取最近一次审核通过的资料；自营与没通过审核的为空（#1069）。 */
    Optional<SellerDisclosure> disclosure(long sellerId);

    /** 买家自己寄回退货时寄到哪里，取最近一次审核通过的资料；自营与没通过审核的为空（#1074）。 */
    Optional<SellerAddress> returnAddress(long sellerId);

    /** 营业执照文件的存储键，取最近一次审核通过的资料；只有中国站公示，其他为空（#1073）。 */
    Optional<String> licenseFile(long sellerId);

    /**
     * @param dueSoon 已进入提醒期或逾期，要商家确认
     * @param suspended 因逾期没确认被暂停
     */
    record ProfileReview(Instant confirmedAt, Instant dueAt, boolean dueSoon, boolean suspended) {}

    /**
     * @param address 完整地址；个人用住宅地址经营的只有省州与国家
     * @param homeAddress 地址没有完整公示，因为是住宅
     * @param registrationNo 统一社会信用代码；美国站为空（税号不公示）
     */
    record SellerDisclosure(
            String shopName,
            String legalName,
            String address,
            boolean homeAddress,
            String phone,
            String email,
            String registrationNo) {}

    // ---- 平台侧 ----

    /** 全部平台入驻商家的身份信息，向税务与市场监管部门报送用；含联系人明文，调用方要记审计（#1073）。 */
    List<SellerIdentity> marketplaceIdentities();

    /** @param registrationNo 统一社会信用代码；@param status 商家状态；@param joinedAt 建立商家的时间 */
    record SellerIdentity(
            long sellerId,
            String shopName,
            String legalName,
            String registrationNo,
            String businessType,
            String address,
            String contactName,
            String contactPhone,
            String status,
            Instant joinedAt) {

        @Override
        public String toString() {
            return "SellerIdentity[sellerId=" + sellerId + "]";
        }
    }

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
     * @param contactPhone 会向买家公示
     * @param payout 查看时账号只有后四位
     * @param publicEmail 向买家公示的邮箱，空为店长邮箱
     * @param homeAddress 个人在住宅经营：只公示省州与国家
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
            List<SellerDocument> documents,
            String publicEmail,
            Boolean homeAddress) {

        public SellerProfile(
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
            this(
                    businessType,
                    legalName,
                    shopName,
                    registrationNo,
                    categories,
                    contactName,
                    contactPhone,
                    businessAddress,
                    returnAddress,
                    payout,
                    documents,
                    null,
                    null);
        }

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
