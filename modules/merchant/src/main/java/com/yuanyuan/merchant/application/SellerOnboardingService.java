package com.yuanyuan.merchant.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.merchant.api.MerchantError;
import com.yuanyuan.merchant.api.SellerAccountApi;
import com.yuanyuan.merchant.api.SellerOnboardingApi;
import com.yuanyuan.merchant.api.SellerRole;
import com.yuanyuan.merchant.api.SellerStatus;
import com.yuanyuan.merchant.domain.ProfileRules;
import com.yuanyuan.merchant.infrastructure.SellerApplicationMapper;
import com.yuanyuan.merchant.infrastructure.SellerApplicationMapper.SellerListRow;
import com.yuanyuan.merchant.infrastructure.SellerApplicationRow;
import com.yuanyuan.merchant.infrastructure.SellerMapper;
import com.yuanyuan.merchant.infrastructure.SellerRow;
import com.yuanyuan.merchant.infrastructure.SellerStaffMapper;
import com.yuanyuan.merchant.infrastructure.SellerStaffRow;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 商家入驻（变更 iteration-5 #1065）。 */
@Service
class SellerOnboardingService implements SellerOnboardingApi {

    static final String SUBMITTED = "SUBMITTED";
    static final String APPROVED = "APPROVED";
    static final String REJECTED = "REJECTED";
    private static final String THIRD_PARTY = "THIRD_PARTY";

    /** 新店的售后时限，与自营店铺的初始值相同。 */
    static final String AFTERSALE_CONFIG =
            "{\"handleTimeout\":\"PT48H\",\"returnShipTimeout\":\"P30D\",\"inspectTimeout\":\"P3D\","
                    + "\"autoApproveRefundOnlyBeforeShip\":true}";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final SellerApplicationMapper applications;
    private final SellerMapper sellers;
    private final SellerStaffMapper staff;
    private final SellerAccountApi accounts;
    private final ProfileReviewService reviews;
    private final ObjectProvider<SecretCipher> cipher;
    private final IdGenerator ids;
    private final Clock clock;

    SellerOnboardingService(
            SellerApplicationMapper applications,
            SellerMapper sellers,
            SellerStaffMapper staff,
            SellerAccountApi accounts,
            ProfileReviewService reviews,
            ObjectProvider<SecretCipher> cipher,
            IdGenerator ids,
            Clock clock) {
        this.applications = applications;
        this.sellers = sellers;
        this.staff = staff;
        this.accounts = accounts;
        this.reviews = reviews;
        this.cipher = cipher;
        this.ids = ids;
        this.clock = clock;
    }

    /** profile_enc 里的内容。 */
    record Sensitive(
            String contactName,
            String contactPhone,
            SellerAddress businessAddress,
            SellerAddress returnAddress,
            SellerPayout payout,
            String publicEmail,
            Boolean homeAddress) {

        @Override
        public String toString() {
            return "Sensitive[]";
        }
    }

    @Override
    public Optional<ApplicationView> latest(long sellerId) {
        return history(sellerId).stream().findFirst();
    }

    @Override
    @Transactional
    public ApplicationView submit(long sellerId, long staffId, SellerProfile profile) {
        SellerRow seller = thirdParty(sellerId);
        SellerProfile p = ProfileRules.check(
                keepPayout(profile, sellerId), sellerId, seller.cooperationMode, SiteContext.chinaSite());
        SellerApplicationRow r = new SellerApplicationRow();
        r.id = ids.nextId();
        r.sellerId = sellerId;
        r.kind = SellerStatus.ONBOARDING.equals(seller.status) ? "ONBOARDING" : "CHANGE";
        r.status = SUBMITTED;
        r.legalName = p.legalName();
        r.shopName = p.shopName();
        r.businessType = p.businessType();
        r.registrationNo = p.registrationNo();
        r.categories = p.categories();
        r.profileEnc = cipher.getObject()
                .encrypt(JSON.writeValueAsString(new Sensitive(
                                p.contactName(),
                                p.contactPhone(),
                                p.businessAddress(),
                                p.returnAddress(),
                                p.payout(),
                                p.publicEmail(),
                                p.homeAddress()))
                        .getBytes(StandardCharsets.UTF_8));
        r.documents = JSON.writeValueAsString(p.documents());
        r.submittedBy = staffId;
        r.submittedAt = now();
        try {
            applications.insert(r);
        } catch (DuplicateKeyException e) {
            throw new BizException(MerchantError.MERCHANT_APPLICATION_PENDING);
        }
        return view(r);
    }

    /** 页面只拿得到打码的账号：原样提交回来表示没改，沿用上一次的明文。 */
    private SellerProfile keepPayout(SellerProfile p, long sellerId) {
        if (p == null
                || p.payout() == null
                || p.payout().accountNo() == null
                || !p.payout().accountNo().startsWith("*")) {
            return p;
        }
        SellerPayout previous = rows(sellerId).stream()
                .findFirst()
                .map(r -> sensitive(r).payout())
                .filter(old -> old.masked().accountNo().equals(p.payout().accountNo()))
                .orElse(null);
        SellerPayout payout = previous == null
                ? p.payout()
                : new SellerPayout(
                        p.payout().accountHolder(),
                        p.payout().bankName(),
                        p.payout().bankCode(),
                        previous.accountNo());
        return new SellerProfile(
                p.businessType(),
                p.legalName(),
                p.shopName(),
                p.registrationNo(),
                p.categories(),
                p.contactName(),
                p.contactPhone(),
                p.businessAddress(),
                p.returnAddress(),
                payout,
                p.documents(),
                p.publicEmail(),
                p.homeAddress());
    }

    @Override
    @Transactional
    public SellerDetail invite(String sellerName, CooperationMode mode, String ownerEmail, String ownerName) {
        String name = sellerName == null ? "" : sellerName.strip();
        if (name.isEmpty() || name.length() > 128 || mode == null || mode == CooperationMode.SELF) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        LocalDateTime now = now();
        SellerRow r = new SellerRow();
        r.id = ids.nextId();
        r.name = name;
        r.type = THIRD_PARTY;
        r.status = SellerStatus.ONBOARDING;
        r.cooperationMode = mode;
        r.contactEmail = SellerAccountService.email(ownerEmail);
        r.createdAt = now;
        r.updatedAt = now;
        sellers.insert(r);
        accounts.inviteStaff(r.id, r.contactEmail, ownerName, SellerRole.OWNER);
        return seller(r.id);
    }

    @Override
    public PageResult<SellerSummary> sellers(SellerFilter f, PageQuery page) {
        String status = blankToNull(f.status());
        String keyword = blankToNull(f.keyword());
        long keywordId = keyword != null && keyword.matches("\\d{1,18}") ? Long.parseLong(keyword) : -1;
        return PageResult.of(
                applications.sellers(status, keyword, keywordId, f.pendingOnly(), page.size(), page.offset()).stream()
                        .map(SellerOnboardingService::summary)
                        .toList(),
                applications.countSellers(status, keyword, keywordId, f.pendingOnly()),
                page);
    }

    @Override
    public SellerDetail seller(long sellerId) {
        SellerRow r = thirdParty(sellerId);
        List<ApplicationView> history = history(sellerId);
        Long pending = history.stream()
                .filter(a -> SUBMITTED.equals(a.status()))
                .map(ApplicationView::applicationId)
                .findFirst()
                .orElse(null);
        return new SellerDetail(
                new SellerSummary(
                        r.id,
                        r.name,
                        r.legalName,
                        r.cooperationMode,
                        r.status,
                        pending,
                        SellerAccountService.instant(r.createdAt)),
                history,
                accounts.listStaff(sellerId));
    }

    @Override
    @Transactional
    public ApplicationView review(long applicationId, boolean approved, String note, long operatorId) {
        SellerApplicationRow r = application(applicationId);
        String text = blankToNull(note);
        if ((!approved && text == null) || (text != null && text.length() > 500)) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        LocalDateTime now = now();
        int n = applications.update(
                null,
                new UpdateWrapper<SellerApplicationRow>()
                        .eq("id", applicationId)
                        .eq("status", SUBMITTED)
                        .set("status", approved ? APPROVED : REJECTED)
                        .set("reviewed_by", operatorId)
                        .set("reviewed_at", now)
                        .set("review_note", text));
        if (n == 0) {
            throw new BizException(MerchantError.MERCHANT_APPLICATION_REVIEWED);
        }
        if (approved) {
            apply(r, now);
        }
        return view(applications.selectById(applicationId));
    }

    private void apply(SellerApplicationRow r, LocalDateTime now) {
        SellerRow seller = thirdParty(r.sellerId);
        if (SellerStatus.CLOSED.equals(seller.status)) {
            throw new BizException(MerchantError.MERCHANT_SELLER_STATE);
        }
        boolean opening = SellerStatus.ONBOARDING.equals(seller.status);
        int n = sellers.update(
                null,
                new UpdateWrapper<SellerRow>()
                        .eq("id", r.sellerId)
                        .eq("status", seller.status)
                        .set("name", r.shopName)
                        .set("legal_name", r.legalName)
                        .set("profile_confirmed_at", now)
                        .set("profile_reminded_at", null)
                        .set(
                                "status",
                                opening || ProfileReviewService.overdue(seller) ? SellerStatus.ACTIVE : seller.status)
                        .set("suspend_reason", ProfileReviewService.overdue(seller) ? null : seller.suspendReason)
                        .set("updated_at", now));
        if (n == 0) {
            throw new BizException(CommonError.COMMON_CONFLICT);
        }
        String returnAddress = JSON.writeValueAsString(sensitive(r).returnAddress());
        if (opening) {
            // 一个商家一个店铺，店铺 id 等于商家 id（商品模块按此取 offer.shop_id）
            applications.insertShop(r.sellerId, r.sellerId, r.shopName, returnAddress, AFTERSALE_CONFIG, now);
        } else {
            applications.updateShop(r.sellerId, r.shopName, returnAddress, now);
        }
    }

    @Override
    public Optional<SellerPayout> approvedPayout(long sellerId) {
        thirdParty(sellerId);
        return approved(sellerId).map(r -> sensitive(r).payout());
    }

    @Override
    public SellerPayout applicationPayout(long applicationId) {
        SellerPayout p = sensitive(application(applicationId)).payout();
        if (p == null) {
            throw new BizException(MerchantError.MERCHANT_APPLICATION_NOT_FOUND);
        }
        return p;
    }

    @Override
    @Transactional
    public SellerDetail changeStatus(long sellerId, String status) {
        String from = thirdParty(sellerId).status;
        boolean allowed = switch (String.valueOf(status)) {
            case SellerStatus.SUSPENDED -> SellerStatus.ACTIVE.equals(from);
            case SellerStatus.ACTIVE -> SellerStatus.SUSPENDED.equals(from);
            // 已经营的商家还有订单、售后与结算要处理，不能直接关闭
            case SellerStatus.CLOSED -> SellerStatus.ONBOARDING.equals(from);
            default -> false;
        };
        if (!allowed
                || sellers.update(
                                null,
                                new UpdateWrapper<SellerRow>()
                                        .eq("id", sellerId)
                                        .eq("status", from)
                                        .set("status", status)
                                        .set(
                                                "suspend_reason",
                                                SellerStatus.SUSPENDED.equals(status)
                                                        ? ProfileReviewService.OPERATOR
                                                        : null)
                                        .set("updated_at", now()))
                        == 0) {
            throw new BizException(MerchantError.MERCHANT_SELLER_STATE);
        }
        if (SellerStatus.CLOSED.equals(status)) {
            staff.update(
                    null,
                    new UpdateWrapper<SellerStaffRow>()
                            .eq("seller_id", sellerId)
                            .set("status", SellerAccountService.DISABLED)
                            .set("login_email", null)
                            .set("updated_at", now())
                            .setSql("session_epoch = session_epoch + 1")
                            .setSql("version = version + 1"));
            applications.update(
                    null,
                    new UpdateWrapper<SellerApplicationRow>()
                            .eq("seller_id", sellerId)
                            .eq("status", SUBMITTED)
                            .set("status", REJECTED)
                            .set("reviewed_at", now()));
        }
        return seller(sellerId);
    }

    @Override
    public ProfileReview confirmProfile(long sellerId) {
        return reviews.confirm(thirdParty(sellerId));
    }

    @Override
    public Optional<ProfileReview> profileReview(long sellerId) {
        return reviews.view(thirdParty(sellerId));
    }

    @Override
    public Optional<SellerDisclosure> disclosure(long sellerId) {
        SellerRow seller = sellers.selectById(sellerId);
        if (seller == null || !THIRD_PARTY.equals(seller.type)) {
            return Optional.empty();
        }
        return approved(sellerId).map(r -> {
            Sensitive p = sensitive(r);
            boolean home = Boolean.TRUE.equals(p.homeAddress());
            return new SellerDisclosure(
                    r.shopName,
                    r.legalName,
                    ProfileRules.publicAddress(p.businessAddress(), home),
                    home,
                    p.contactPhone(),
                    p.publicEmail() == null ? seller.contactEmail : p.publicEmail(),
                    SiteContext.chinaSite() ? r.registrationNo : null);
        });
    }

    @Override
    public Optional<SellerAddress> returnAddress(long sellerId) {
        SellerRow seller = sellers.selectById(sellerId);
        return seller == null || !THIRD_PARTY.equals(seller.type)
                ? Optional.empty()
                : approved(sellerId).map(r -> sensitive(r).returnAddress());
    }

    @Override
    public Optional<String> licenseFile(long sellerId) {
        SellerRow seller = sellers.selectById(sellerId);
        if (!SiteContext.chinaSite()
                || seller == null
                || !THIRD_PARTY.equals(seller.type)
                || seller.cooperationMode != CooperationMode.MARKETPLACE) {
            return Optional.empty();
        }
        return approved(sellerId)
                .flatMap(r -> view(r).profile().documents().stream()
                        .filter(d -> "BUSINESS_LICENSE".equals(d.type()))
                        .map(SellerDocument::key)
                        .findFirst());
    }

    @Override
    public List<SellerIdentity> marketplaceIdentities() {
        return sellers
                .selectList(new QueryWrapper<SellerRow>()
                        .eq("type", THIRD_PARTY)
                        .eq("cooperation_mode", CooperationMode.MARKETPLACE.name())
                        .orderByAsc("id"))
                .stream()
                .flatMap(s -> approved(s.id).stream().map(r -> {
                    Sensitive p = sensitive(r);
                    return new SellerIdentity(
                            s.id,
                            r.shopName,
                            r.legalName,
                            r.registrationNo,
                            r.businessType,
                            ProfileRules.publicAddress(p.businessAddress(), false),
                            p.contactName(),
                            p.contactPhone(),
                            s.status,
                            SellerAccountService.instant(s.createdAt));
                }))
                .toList();
    }

    /** 最近一次审核通过的资料。 */
    private Optional<SellerApplicationRow> approved(long sellerId) {
        return rows(sellerId).stream().filter(r -> APPROVED.equals(r.status)).findFirst();
    }

    private SellerRow thirdParty(long sellerId) {
        SellerRow r = sellers.selectById(sellerId);
        if (r == null || !THIRD_PARTY.equals(r.type)) {
            throw new BizException(
                    CommonError.COMMON_NOT_FOUND, MessageText.variant(CommonError.COMMON_NOT_FOUND, "merchant.seller"));
        }
        return r;
    }

    private SellerApplicationRow application(long id) {
        SellerApplicationRow r = applications.selectById(id);
        if (r == null) {
            throw new BizException(MerchantError.MERCHANT_APPLICATION_NOT_FOUND);
        }
        return r;
    }

    private List<SellerApplicationRow> rows(long sellerId) {
        return applications.selectList(new QueryWrapper<SellerApplicationRow>()
                .eq("seller_id", sellerId)
                .orderByDesc("id"));
    }

    private List<ApplicationView> history(long sellerId) {
        return rows(sellerId).stream().map(this::view).toList();
    }

    private Sensitive sensitive(SellerApplicationRow r) {
        return JSON.readValue(
                new String(cipher.getObject().decrypt(r.profileEnc), StandardCharsets.UTF_8), Sensitive.class);
    }

    private ApplicationView view(SellerApplicationRow r) {
        Sensitive s = sensitive(r);
        return new ApplicationView(
                r.id,
                r.sellerId,
                r.kind,
                r.status,
                new SellerProfile(
                        r.businessType,
                        r.legalName,
                        r.shopName,
                        r.registrationNo,
                        r.categories,
                        s.contactName(),
                        s.contactPhone(),
                        s.businessAddress(),
                        s.returnAddress(),
                        s.payout() == null ? null : s.payout().masked(),
                        List.of(JSON.readValue(r.documents, SellerDocument[].class)),
                        s.publicEmail(),
                        s.homeAddress()),
                SellerAccountService.instant(r.submittedAt),
                SellerAccountService.instant(r.reviewedAt),
                r.reviewedBy,
                r.reviewNote);
    }

    private static SellerSummary summary(SellerListRow r) {
        return new SellerSummary(
                r.id(),
                r.name(),
                r.legalName(),
                r.cooperationMode(),
                r.status(),
                r.pendingApplicationId(),
                SellerAccountService.instant(r.createdAt()));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
