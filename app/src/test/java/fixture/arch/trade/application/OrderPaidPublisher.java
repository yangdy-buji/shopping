package fixture.arch.trade.application;

import fixture.arch.events.trade.OrderPaid;

/** 正例：交易构造自己的事件，不应被“事件只能由所属的发布模块构造”报告。 */
public class OrderPaidPublisher {
    OrderPaid publish() {
        return new OrderPaid("P3", null);
    }
}
