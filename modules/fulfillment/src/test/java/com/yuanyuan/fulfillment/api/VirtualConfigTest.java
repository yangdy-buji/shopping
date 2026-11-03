package com.yuanyuan.fulfillment.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.DefaultMessages;
import com.yuanyuan.common.model.FulfillmentType;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 虚拟商品履约配置的校验与解析（商品上架、发品协议、发券共用；迭代 5 切片 5A）。 */
class VirtualConfigTest {

    @Test
    void validVoucherConfigParsesWithDefaults() {
        Map<String, Object> cfg = Map.of("totalUses", 12, "validDays", 365, "allStores", true);
        assertThat(VirtualConfig.validate(FulfillmentType.VOUCHER, cfg)).isEmpty();
        VirtualConfig.Voucher v = VirtualConfig.voucher(cfg);
        assertThat(v.totalUses()).isEqualTo(12);
        assertThat(v.maxUsesPerRedemption()).isEqualTo(1);
        assertThat(v.refundPolicy()).isEqualTo(VirtualConfig.RefundPolicy.EXPIRE_AUTO_REFUND);
        assertThat(v.storeEligible(99)).isTrue();
        Instant at = Instant.parse("2026-11-03T00:00:00Z");
        assertThat(v.validToFrom(at)).isEqualTo(at.plusSeconds(365L * 86400));
    }

    @Test
    void fixedExpiryEndsAtTheBusinessDayEndInLosAngeles() {
        VirtualConfig.Voucher v =
                VirtualConfig.voucher(Map.of("totalUses", "3", "validTo", "2027-01-31", "storeIds", List.of(1, "2")));
        assertThat(v.validTo()).isEqualTo(LocalDate.of(2027, 1, 31));
        assertThat(v.validToFrom(Instant.EPOCH)).isEqualTo(Instant.parse("2027-02-01T07:59:59.999Z"));
        assertThat(v.storeIds()).containsExactly(1L, 2L);
        assertThat(v.storeEligible(3)).isFalse();
    }

    @Test
    void voucherIssuesHaveFieldsAndMessages() {
        assertThat(VirtualConfig.validate(FulfillmentType.VOUCHER, Map.of()))
                .extracting(VirtualConfig.Issue::variant)
                .containsExactly("missing");
        List<VirtualConfig.Issue> issues = VirtualConfig.validate(
                FulfillmentType.VOUCHER,
                Map.of(
                        "totalUses", 0,
                        "validDays", 10,
                        "validTo", "2027-01-01",
                        "maxUsesPerRedemption", 5,
                        "refundPolicy", "SOMETIMES"));
        assertThat(issues)
                .extracting(VirtualConfig.Issue::variant)
                .containsExactly("totalUses", "validity", "stores", "maxUsesPerRedemption", "refundPolicy");
        for (VirtualConfig.Issue i : issues) {
            assertThat(DefaultMessages.find(i.text())).isPresent();
        }
        assertThat(VirtualConfig.validate(FulfillmentType.PHYSICAL, null)).isEmpty();
    }

    @Test
    void credentialRejectsProvisioningAndEmailDeliveryInPhaseOne() {
        assertThat(VirtualConfig.validate(FulfillmentType.CREDENTIAL, Map.of("source", "POOL")))
                .isEmpty();
        assertThat(VirtualConfig.validate(FulfillmentType.CREDENTIAL, Map.of("source", "PROVISIONED")))
                .extracting(VirtualConfig.Issue::variant)
                .containsExactly("provisioned");
        assertThat(VirtualConfig.validate(FulfillmentType.CREDENTIAL, Map.of("source", "POOL", "delivery", "EMAIL")))
                .extracting(VirtualConfig.Issue::variant)
                .containsExactly("emailDelivery");
        VirtualConfig.Credential c = VirtualConfig.credential(Map.of("source", "pool"));
        assertThat(c.autoCompleteDays()).isEqualTo(3);
        assertThat(c.lowStockThreshold()).isEqualTo(10);
        assertThatThrownBy(() -> VirtualConfig.credential(Map.of("source", "X")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).messageKey())
                .isEqualTo("FUL_CONFIG_INVALID.source");
    }

    @Test
    void displayTermsForTheProductPage() {
        assertThat(VirtualConfig.display(
                        FulfillmentType.VOUCHER,
                        Map.of(
                                "totalUses",
                                4,
                                "validDays",
                                30,
                                "storeIds",
                                List.of(1),
                                "refundPolicy",
                                "NON_REFUNDABLE")))
                .containsEntry("totalUses", 4)
                .containsEntry("validDays", 30)
                .containsEntry("allStores", false)
                .containsEntry("storeCount", 1)
                .containsEntry("refundPolicy", "NON_REFUNDABLE");
        assertThat(VirtualConfig.display(FulfillmentType.CREDENTIAL, Map.of("source", "POOL")))
                .containsEntry("refundableAfterView", false)
                .containsEntry("delivery", "LINK");
        assertThat(VirtualConfig.display(FulfillmentType.VOUCHER, Map.of())).isEmpty();
        assertThat(VirtualConfig.display(FulfillmentType.PHYSICAL, Map.of("x", 1)))
                .isEmpty();
    }
}
