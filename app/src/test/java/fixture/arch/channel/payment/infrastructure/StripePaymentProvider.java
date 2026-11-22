package fixture.arch.channel.payment.infrastructure;

/** 违规（平台 SPI 计划 MC）：旧实现删除后，Stripe 渠道实现类放在平台的 infrastructure 里（M5 时 infrastructure.legacy 是豁免包）。 */
public class StripePaymentProvider {
    public com.stripe.fixture.SdkClientStandIn options() {
        return com.stripe.fixture.SdkClientStandIn.options();
    }
}
