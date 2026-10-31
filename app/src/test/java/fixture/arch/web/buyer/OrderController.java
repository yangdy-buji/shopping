package fixture.arch.web.buyer;

import fixture.arch.channel.payment.StripeClient;
import fixture.arch.trade.domain.Order;

/** 反例：web 直接访问 domain 与 channel。 */
public class OrderController {
    Order order;
    StripeClient stripe;
}
