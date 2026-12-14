package com.yuanyuan.aftersale.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.ReturnMethod;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.BuyerRisk;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.PolicyConfig;
import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Currency;
import java.util.EnumSet;
import org.junit.jupiter.api.Test;

/** 退货方式按站点：中国站预付退货是快递上门取件，没有免打印二维码（cn-#70）。 */
class ReturnMethodsBySiteTest {

    private static final Currency CNY = Currency.getInstance("CNY");

    private static Money cny(String v) {
        return Money.of(new BigDecimal(v), CNY);
    }

    private static final PolicyConfig CFG = new PolicyConfig(
            7, 90, false, cny("10.00"), cny("100.00"), Duration.ofHours(48), cny("100.00"), 2, cny("7.99"));
    private static final BuyerRisk RISK = new BuyerRisk("LOW", false, 0);

    @Test
    void chinaSiteOffersPickupAndSelfShipWithoutQrCode() {
        assertThat(AftersaleEligibility.returnMethods(
                        EnumSet.of(AftersaleType.RETURN_REFUND), RISK, cny("59.00"), CFG, true))
                .containsExactly(ReturnMethod.PREPAID_LABEL, ReturnMethod.BUYER_SELF);
    }

    @Test
    void usSiteKeepsAllThreeShipBackMethods() {
        assertThat(AftersaleEligibility.returnMethods(
                        EnumSet.of(AftersaleType.RETURN_REFUND), RISK, cny("59.00"), CFG, false))
                .containsExactly(ReturnMethod.PREPAID_LABEL, ReturnMethod.QR_CODE, ReturnMethod.BUYER_SELF);
    }
}
