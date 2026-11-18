package fixture.arch.channel.payment.infrastructure.legacy;

/** 合规（平台 SPI 计划 M5）：旧实现包里的 Stripe 实现可以用 SDK。 */
public class StripePaymentProvider {
    public com.stripe.net.RequestOptions options() {
        return LegacyStripeUse.options();
    }
}
