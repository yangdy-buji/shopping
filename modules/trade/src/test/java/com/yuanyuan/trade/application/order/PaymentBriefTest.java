package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.events.payment.PaySucceeded;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** 订单的支付方式摘要（迭代 5 切片 5E）：卡为“品牌 •••• 尾号”，PayPal 只写 PayPal（不展示账户邮箱）。 */
class PaymentBriefTest {

    static PaySucceeded paid(String provider, String method, String brand, String last4) {
        Instant now = Instant.parse("2026-11-20T10:00:00Z");
        return new PaySucceeded(
                "e1",
                "P1",
                now,
                "PAY1",
                "P1",
                "NORMAL",
                "BUYER",
                "TXN1",
                Money.usd("10"),
                provider,
                method,
                "C1",
                brand,
                last4,
                null,
                now,
                "self.vsmall.2c");
    }

    @Test
    void cardAndPayPalBriefs() {
        assertThat(OrderPaymentListener.brief(paid("stripe", "CARD", "visa", "4242")))
                .isEqualTo("Visa •••• 4242");
        assertThat(OrderPaymentListener.brief(paid("paypal", "PAYPAL", "paypal", null)))
                .isEqualTo("PayPal");
        assertThat(OrderPaymentListener.brief(paid("stripe", "CARD", null, null)))
                .isEqualTo("Card");
        // 显示名统一（UAT E8，变更 iteration-5 #752）
        assertThat(OrderPaymentListener.brief(paid("stripe", "CARD", "amex", "0005")))
                .isEqualTo("American Express •••• 0005");
        assertThat(OrderPaymentListener.brief(paid("stripe", "APPLE_PAY", null, null)))
                .isEqualTo("Apple Pay");
        assertThat(OrderPaymentListener.brief(paid("paypal", "WALLET", "paypal", "1234")))
                .isEqualTo("PayPal");
        // 零元单内部“无需支付”（变更 iteration-5 #781）
        assertThat(OrderPaymentListener.brief(paid("internal", "NONE", null, null)))
                .isEqualTo("No payment needed");
    }
}
