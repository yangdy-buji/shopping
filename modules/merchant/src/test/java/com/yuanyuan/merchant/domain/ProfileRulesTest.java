package com.yuanyuan.merchant.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.merchant.api.SellerOnboardingApi.SellerAddress;
import com.yuanyuan.merchant.api.SellerOnboardingApi.SellerDocument;
import com.yuanyuan.merchant.api.SellerOnboardingApi.SellerPayout;
import com.yuanyuan.merchant.api.SellerOnboardingApi.SellerProfile;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 入驻资料校验：两站登记号、必备材料、收款账户与材料归属（iteration-5 #1065）。 */
class ProfileRulesTest {

    static final SellerAddress CN = new SellerAddress("张三", "13800000000", "测试路 1 号", null, "杭州市", "浙江省", null, "CN");
    static final SellerAddress US =
            new SellerAddress("Ann", "+1 415 555 0100", "1 Main St", null, "SF", "CA", "94105", "US");
    static final SellerPayout PAYOUT = new SellerPayout("某公司", "某银行", "某支行", "6222 0000 1111 2222");
    static final SellerDocument LICENSE =
            new SellerDocument("BUSINESS_LICENSE", "seller-docs/7/0123456789abcdef0123456789abcdef.pdf", "a.pdf");

    static SellerProfile profile(
            String type, String no, SellerAddress address, SellerPayout payout, SellerDocument... docs) {
        return new SellerProfile(
                type, "某公司", "某店", no, "厨具", "张三", address.phone(), address, address, payout, List.of(docs));
    }

    static String field(SellerProfile p, CooperationMode mode, boolean china) {
        BizException e = catchThrowableOfType(BizException.class, () -> ProfileRules.check(p, 7, mode, china));
        return e == null ? null : (String) e.details().get("field");
    }

    @Test
    void chinaNeedsCreditCodeAndBusinessLicense() {
        CooperationMode mode = CooperationMode.CONSIGNMENT;
        String code = "91330110ma0000000x";
        SellerProfile ok = ProfileRules.check(profile("COMPANY", code, CN, PAYOUT, LICENSE), 7, mode, true);
        assertThat(ok.registrationNo()).isEqualTo("91330110MA0000000X");
        assertThat(ok.payout().accountNo()).isEqualTo("6222000011112222");
        assertThat(field(profile("COMPANY", "12-3456789", CN, PAYOUT, LICENSE), mode, true))
                .isEqualTo("registrationNo");
        assertThat(field(profile("INDIVIDUAL", null, CN, PAYOUT, LICENSE), mode, true))
                .isEqualTo("registrationNo");
        SellerDocument other = new SellerDocument("OTHER", LICENSE.key(), "a.pdf");
        assertThat(field(profile("COMPANY", code, CN, PAYOUT, other), mode, true))
                .isEqualTo("documents");
        assertThat(field(profile("COMPANY", code, CN, null, LICENSE), CooperationMode.MARKETPLACE, true))
                .isEqualTo("payout");
    }

    @Test
    void usIndividualsMaySkipTheNumberAndMarketplaceSellersThePayout() {
        assertThat(field(profile("INDIVIDUAL", null, US, null, LICENSE), CooperationMode.MARKETPLACE, false))
                .isNull();
        assertThat(field(profile("COMPANY", null, US, null, LICENSE), CooperationMode.MARKETPLACE, false))
                .isEqualTo("registrationNo");
        assertThat(field(profile("COMPANY", "123456789", US, null, LICENSE), CooperationMode.CONSIGNMENT, false))
                .isEqualTo("payout");
    }

    @Test
    void homeAddressesAreOnlyPartlyPublished() {
        assertThat(ProfileRules.publicAddress(US, false)).isEqualTo("1 Main St, SF, CA 94105, US");
        assertThat(ProfileRules.publicAddress(US, true)).isEqualTo("CA, US");
        assertThat(ProfileRules.publicAddress(CN, false)).isEqualTo("浙江省杭州市测试路 1 号");
        assertThat(ProfileRules.publicAddress(CN, true)).isEqualTo("浙江省");
    }

    @Test
    void onlyIndividualsMayHideTheAddressAndTheEmailIsChecked() {
        SellerProfile p = withPublic(profile("INDIVIDUAL", null, US, null, LICENSE), " shop@example.test ", true);
        SellerProfile ok = ProfileRules.check(p, 7, CooperationMode.MARKETPLACE, false);
        assertThat(ok.homeAddress()).isTrue();
        assertThat(ok.publicEmail()).isEqualTo("shop@example.test");
        SellerProfile company = withPublic(profile("COMPANY", "12-3456789", US, null, LICENSE), null, true);
        assertThat(ProfileRules.check(company, 7, CooperationMode.MARKETPLACE, false)
                        .homeAddress())
                .isFalse();
        assertThat(field(withPublic(p, "nope", false), CooperationMode.MARKETPLACE, false))
                .isEqualTo("publicEmail");
    }

    static SellerProfile withPublic(SellerProfile p, String email, boolean home) {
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
                p.payout(),
                p.documents(),
                email,
                home);
    }

    @Test
    void documentsMustBelongToTheSeller() {
        assertThat(ProfileRules.isDocumentKey(LICENSE.key(), 7)).isTrue();
        assertThat(ProfileRules.isDocumentKey(LICENSE.key(), 8)).isFalse();
        assertThat(ProfileRules.isDocumentKey("seller-docs/7/../8/0123456789abcdef0123456789abcdef.pdf", 7))
                .isFalse();
        assertThat(ProfileRules.isDocumentKey(null, 7)).isFalse();
    }
}
