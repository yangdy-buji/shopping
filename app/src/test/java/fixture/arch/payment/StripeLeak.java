package fixture.arch.payment;

import com.stripe.model.PaymentIntent;

/** 反例：领域模块直接使用 Stripe SDK。 */
public class StripeLeak {
    PaymentIntent intent;
}
