package fixture.arch.channel.payment.application;

/** 违规（平台 SPI 计划 M5）：旧实现包之外的平台类引用 Stripe SDK。 */
public class StripeLeak {
    public com.stripe.net.RequestOptions options() {
        return com.stripe.net.RequestOptions.builder().build();
    }
}
