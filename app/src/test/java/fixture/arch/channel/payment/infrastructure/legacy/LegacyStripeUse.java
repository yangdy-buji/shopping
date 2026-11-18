package fixture.arch.channel.payment.infrastructure.legacy;

/** 合规：旧实现包里引用 Stripe SDK。 */
public class LegacyStripeUse {
    static com.stripe.net.RequestOptions options() {
        return com.stripe.net.RequestOptions.builder().build();
    }
}
