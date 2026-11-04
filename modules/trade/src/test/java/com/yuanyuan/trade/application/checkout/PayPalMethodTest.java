package com.yuanyuan.trade.application.checkout;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.payment.api.PaymentMethodType;
import com.yuanyuan.trade.api.CheckoutApi.CheckPaymentRiskCommand;
import org.junit.jupiter.api.Test;

/** 提交时的支付方式与风控身份类型（迭代 5 切片 5E）：PAYPAL 走 PayPal、身份类型 PAYPAL；其余按卡。 */
class PayPalMethodTest {

    @Test
    void methodAndIdentityType() {
        assertThat(CheckoutApplicationService.methodOf("PAYPAL")).isEqualTo(PaymentMethodType.PAYPAL);
        assertThat(CheckoutApplicationService.methodOf("paypal")).isEqualTo(PaymentMethodType.PAYPAL);
        assertThat(CheckoutApplicationService.methodOf("APPLE_PAY")).isEqualTo(PaymentMethodType.CARD);
        assertThat(CheckoutApplicationService.methodOf(null)).isEqualTo(PaymentMethodType.CARD);
        assertThat(CheckoutApplicationService.identityType(PaymentMethodType.PAYPAL))
                .isEqualTo("PAYPAL");
        assertThat(CheckoutApplicationService.identityType(PaymentMethodType.CARD))
                .isEqualTo("CARD");
        // 旧构造器默认 CARD（源码兼容）
        assertThat(new CheckPaymentRiskCommand(1L, "P", "T", "h", "ip", "s", "d").paymentIdentityType())
                .isEqualTo("CARD");
    }
}
