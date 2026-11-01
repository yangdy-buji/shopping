package fixture.arch.events.trade;

import fixture.arch.trade.api.OrderView;

/** 反例：事件负载引用了模块的 api 类型（契约库只能依赖 JDK 与 common-core）。 */
public record OrderPaid(String orderNo, OrderView view) {
    public static OrderPaid of(String orderNo) {
        return new OrderPaid(orderNo, null);
    }
}
