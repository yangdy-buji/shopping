package fixture.arch.payment;

import com.stripe.fixture.SdkClientStandIn;

/** 反例：领域模块直接使用 Stripe SDK（MC 起用同包名替身 {@link SdkClientStandIn}，stripe-java 不在 app 测试 classpath 上）。 */
public class StripeLeak {
    SdkClientStandIn intent;
}
