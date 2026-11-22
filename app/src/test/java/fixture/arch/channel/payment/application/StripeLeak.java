package fixture.arch.channel.payment.application;

/** 违规（平台 SPI 计划 M5、MC）：平台的支付渠道模块里引用 Stripe SDK。 */
public class StripeLeak {
    public com.stripe.fixture.SdkClientStandIn options() {
        return com.stripe.fixture.SdkClientStandIn.options();
    }
}
