package fixture.arch.trade.application;

import fixture.arch.channel.payment.StripeClient;

/** 反例：交易绕过支付模块直接调用支付渠道。 */
public class TaxService {
    StripeClient stripe;
}
