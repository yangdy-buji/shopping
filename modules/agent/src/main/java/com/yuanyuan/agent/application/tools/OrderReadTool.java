package com.yuanyuan.agent.application.tools;

import com.yuanyuan.agent.api.ReadTool;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.trade.api.LineView;
import com.yuanyuan.trade.api.OpsOrderApi;
import com.yuanyuan.trade.api.OrderDetailView;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * {@code orders.get}：经 trade {@link OpsOrderApi#detail} 与 {@link OpsOrderApi#logs}（平台 SPI 计划 N3 步骤 2）。只给订单号、状态、金额、商品行、
 * 州、邮编前 3 位、时间线与包裹承运商；不给收件人姓名、电话、邮箱、街道、城市，不给支付方式摘要（卡品牌与尾号）、扩展参数与服务预约文案，
 * 状态日志只给事件与时间（备注是人写的自由文本，不给）。
 */
@Component
class OrderReadTool implements ReadTool<OrderReadTool.Query, OrderReadTool.Output> {

    private final OpsOrderApi orders;

    OrderReadTool(OpsOrderApi orders) {
        this.orders = orders;
    }

    record Query(String orderNo) {}

    record Line(
            long productId,
            long offerId,
            String itemType,
            String title,
            ToolViews.Amount unitPrice,
            String quantity,
            ToolViews.Amount payAmount,
            String refundedQuantity) {}

    record Price(
            ToolViews.Amount items,
            ToolViews.Amount orderPromo,
            ToolViews.Amount coupon,
            ToolViews.Amount freight,
            ToolViews.Amount shippingDiscount,
            ToolViews.Amount tax,
            ToolViews.Amount regulatoryFee,
            ToolViews.Amount total) {}

    record Event(String label, Instant at) {}

    record Log(String event, String from, String to, String operatorType, Instant at) {}

    record Parcel(String packageNo, String carrier, String latestEvent) {}

    record Output(
            String orderNo,
            String parentOrderNo,
            String status,
            String bizCode,
            String shipToState,
            String shipToZip3,
            String shipToCountry,
            List<Line> lines,
            Price price,
            ToolViews.Amount refundedAmount,
            boolean cancelRequested,
            boolean returningToSender,
            List<Parcel> packages,
            List<Event> timeline,
            List<Log> logs,
            Instant createdAt,
            Instant paidAt) {}

    @Override
    public String name() {
        return "orders.get";
    }

    @Override
    public String description() {
        return "Get one order by order number: status, amounts, items, ship-to state and ZIP prefix, timeline. No buyer contact details.";
    }

    @Override
    public String inputSchema() {
        return """
                {"type":"object","properties":{"orderNo":{"type":"string","description":"Sub-order number"}},\
                "required":["orderNo"],"additionalProperties":false}""";
    }

    @Override
    public Class<Query> queryType() {
        return Query.class;
    }

    @Override
    public Output run(Query query, BizContext biz) {
        OrderDetailView d = orders.detail(ToolInputs.required(query.orderNo()));
        ReceiverSnapshot r = d.receiver();
        var p = d.price();
        Price price = p == null
                ? null
                : new Price(
                        ToolViews.amount(p.itemAmount()),
                        ToolViews.amount(p.orderPromo()),
                        ToolViews.amount(p.coupon()),
                        ToolViews.amount(p.freight()),
                        ToolViews.amount(p.shippingDiscount()),
                        ToolViews.amount(p.tax()),
                        ToolViews.amount(p.regulatoryFee()),
                        ToolViews.amount(p.payAmount()));
        List<Log> logs = orders.logs(d.orderNo()).stream()
                .map(l -> new Log(
                        l.event(),
                        l.from() == null ? null : l.from().name(),
                        l.to() == null ? null : l.to().name(),
                        l.operatorType() == null ? null : l.operatorType().name(),
                        l.at()))
                .toList();
        return new Output(
                d.orderNo(),
                d.parentOrderNo(),
                d.status() == null ? null : d.status().name(),
                d.bizCode(),
                r == null ? null : r.state(),
                r == null ? null : ToolViews.zip3(r.zip()),
                r == null ? null : r.country(),
                d.lines() == null
                        ? List.of()
                        : d.lines().stream().map(OrderReadTool::line).toList(),
                price,
                ToolViews.amount(d.refundedAmount()),
                d.cancelRequested(),
                d.returningToSender(),
                d.packages() == null
                        ? List.of()
                        : d.packages().stream()
                                .map(pk -> new Parcel(pk.packageNo(), pk.carrier(), pk.latestEvent()))
                                .toList(),
                d.timeline() == null
                        ? List.of()
                        : d.timeline().stream()
                                .map(t -> new Event(t.label(), t.at()))
                                .toList(),
                logs,
                d.createdAt(),
                d.paidAt());
    }

    private static Line line(LineView l) {
        return new Line(
                l.productId(),
                l.offerId(),
                l.itemType() == null ? null : l.itemType().name(),
                l.title(),
                ToolViews.amount(l.unitPrice()),
                ToolViews.quantity(l.quantity()),
                ToolViews.amount(l.payAmount()),
                ToolViews.quantity(l.refundedQuantity()));
    }
}
