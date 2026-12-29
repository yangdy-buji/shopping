package com.yuanyuan.merchant.domain;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.merchant.api.MerchantError;
import com.yuanyuan.merchant.api.SellerOnboardingApi;
import com.yuanyuan.merchant.api.SellerOnboardingApi.SellerAddress;
import com.yuanyuan.merchant.api.SellerOnboardingApi.SellerDocument;
import com.yuanyuan.merchant.api.SellerOnboardingApi.SellerPayout;
import com.yuanyuan.merchant.api.SellerOnboardingApi.SellerProfile;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 入驻资料的校验与规整（变更 iteration-5 #1065）。 */
public final class ProfileRules {

    public static final Set<String> DOCUMENT_TYPES =
            Set.of("BUSINESS_LICENSE", "ID_DOCUMENT", "BRAND_AUTHORIZATION", "INDUSTRY_LICENSE", "TAX_FORM", "OTHER");

    static final int MAX_DOCUMENTS = 20;

    /** 统一社会信用代码：不含 I、O、S、V、Z。 */
    private static final Pattern USCC = Pattern.compile("[0-9A-HJ-NPQRTUWXY]{2}\\d{6}[0-9A-HJ-NPQRTUWXY]{10}");

    private static final Pattern EIN = Pattern.compile("\\d{2}-?\\d{7}");
    private static final Pattern PHONE = Pattern.compile("\\+?[0-9 ()\\-]{7,24}");
    private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+\\.[^@\\s]+");
    private static final Pattern COUNTRY = Pattern.compile("[A-Z]{2}");
    private static final Pattern ACCOUNT = Pattern.compile("[0-9A-Za-z]{4,34}");
    private static final Pattern DOCUMENT_FILE = Pattern.compile("[0-9a-f]{32}\\.(pdf|png|jpg|webp)");

    private ProfileRules() {}

    /**
     * @param chinaSite 中国站须有统一社会信用代码与营业执照；美国站的个人经营者可以不填登记号（不收社会安全号）
     * @param mode 美国站平台入驻由支付渠道收款账户放款，收款账户可空；其余须填
     */
    public static SellerProfile check(SellerProfile p, long sellerId, CooperationMode mode, boolean chinaSite) {
        if (p == null) {
            throw invalid("profile");
        }
        String businessType = p.businessType();
        if (!"COMPANY".equals(businessType) && !"INDIVIDUAL".equals(businessType)) {
            throw invalid("businessType");
        }
        String registration = optional(p.registrationNo(), 32, "registrationNo");
        if (registration != null) {
            registration = registration.toUpperCase(Locale.ROOT);
        }
        if (registration == null
                ? chinaSite || "COMPANY".equals(businessType)
                : !(chinaSite ? USCC : EIN).matcher(registration).matches()) {
            throw invalid("registrationNo");
        }
        List<SellerDocument> documents = documents(p.documents(), sellerId);
        if (documents.stream().noneMatch(d -> !chinaSite || "BUSINESS_LICENSE".equals(d.type()))) {
            throw invalid("documents");
        }
        boolean payoutOptional = !chinaSite && mode == CooperationMode.MARKETPLACE;
        return new SellerProfile(
                businessType,
                required(p.legalName(), 255, "legalName"),
                required(p.shopName(), 128, "shopName"),
                registration,
                required(p.categories(), 500, "categories"),
                required(p.contactName(), 64, "contactName"),
                phone(p.contactPhone(), "contactPhone"),
                address(p.businessAddress(), "businessAddress"),
                address(p.returnAddress(), "returnAddress"),
                p.payout() == null && payoutOptional ? null : payout(p.payout()),
                documents,
                email(p.publicEmail()),
                "INDIVIDUAL".equals(businessType) && Boolean.TRUE.equals(p.homeAddress()));
    }

    private static SellerAddress address(SellerAddress a, String field) {
        if (a == null) {
            throw invalid(field);
        }
        String country = required(a.country(), 2, field + ".country");
        if (!COUNTRY.matcher(country).matches()) {
            throw invalid(field + ".country");
        }
        return new SellerAddress(
                required(a.contactName(), 64, field + ".contactName"),
                phone(a.phone(), field + ".phone"),
                required(a.line1(), 255, field + ".line1"),
                optional(a.line2(), 255, field + ".line2"),
                required(a.city(), 64, field + ".city"),
                required(a.region(), 64, field + ".region"),
                "CN".equals(country)
                        ? optional(a.postalCode(), 16, field + ".postalCode")
                        : required(a.postalCode(), 16, field + ".postalCode"),
                country);
    }

    /** 公示用的一行地址；住宅只给省州与国家。 */
    public static String publicAddress(SellerAddress a, boolean home) {
        if (home) {
            return "CN".equals(a.country()) ? a.region() : a.region() + ", " + a.country();
        }
        if ("CN".equals(a.country())) {
            return a.region()
                    + (a.city().equals(a.region()) ? "" : a.city())
                    + a.line1()
                    + (a.line2() == null ? "" : a.line2());
        }
        return a.line1() + (a.line2() == null ? "" : ", " + a.line2()) + ", " + a.city() + ", " + a.region() + " "
                + a.postalCode() + ", " + a.country();
    }

    private static SellerPayout payout(SellerPayout p) {
        if (p == null) {
            throw invalid("payout");
        }
        String account = required(p.accountNo(), 64, "payout.accountNo").replaceAll("[ -]", "");
        if (!ACCOUNT.matcher(account).matches()) {
            throw invalid("payout.accountNo");
        }
        return new SellerPayout(
                required(p.accountHolder(), 255, "payout.accountHolder"),
                required(p.bankName(), 128, "payout.bankName"),
                required(p.bankCode(), 128, "payout.bankCode"),
                account);
    }

    /** key 必须是给这个商家签发的上传地址，防止引用别家的材料。 */
    private static List<SellerDocument> documents(List<SellerDocument> documents, long sellerId) {
        if (documents == null || documents.isEmpty() || documents.size() > MAX_DOCUMENTS) {
            throw invalid("documents");
        }
        Set<String> keys = new HashSet<>();
        for (SellerDocument d : documents) {
            if (d == null
                    || !DOCUMENT_TYPES.contains(String.valueOf(d.type()))
                    || !isDocumentKey(d.key(), sellerId)
                    || !keys.add(d.key())) {
                throw invalid("documents");
            }
            required(d.fileName(), 128, "documents");
        }
        return List.copyOf(documents);
    }

    public static boolean isDocumentKey(String key, long sellerId) {
        String prefix = SellerOnboardingApi.documentPrefix(sellerId);
        return key != null
                && key.startsWith(prefix)
                && DOCUMENT_FILE.matcher(key.substring(prefix.length())).matches();
    }

    private static String email(String v) {
        String s = optional(v, 128, "publicEmail");
        if (s != null && !EMAIL.matcher(s).matches()) {
            throw invalid("publicEmail");
        }
        return s;
    }

    private static String phone(String v, String field) {
        String s = required(v, 24, field);
        if (!PHONE.matcher(s).matches()) {
            throw invalid(field);
        }
        return s;
    }

    private static String required(String v, int max, String field) {
        String s = optional(v, max, field);
        if (s == null) {
            throw invalid(field);
        }
        return s;
    }

    private static String optional(String v, int max, String field) {
        if (v == null || v.isBlank()) {
            return null;
        }
        String s = v.strip();
        if (s.length() > max) {
            throw invalid(field);
        }
        return s;
    }

    private static BizException invalid(String field) {
        return new BizException(
                MerchantError.MERCHANT_APPLICATION_INVALID,
                MerchantError.MERCHANT_APPLICATION_INVALID.defaultMessage(),
                Map.of("field", field));
    }
}
