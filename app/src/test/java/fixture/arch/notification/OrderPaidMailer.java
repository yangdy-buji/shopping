package fixture.arch.notification;

import fixture.arch.channel.tax.StripeTaxClient;
import fixture.arch.events.trade.OrderPaid;

/** 反例：通知模块构造交易的事件（只有 trade 能发布），并调用税务渠道（只有 trade 能调用）。 */
public class OrderPaidMailer {
    StripeTaxClient tax;

    OrderPaid fake() {
        return OrderPaid.of("P1");
    }

    OrderPaid fake2() {
        return new OrderPaid("P2", null);
    }
}
