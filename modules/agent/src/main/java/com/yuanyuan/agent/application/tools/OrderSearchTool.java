package com.yuanyuan.agent.application.tools;

import com.yuanyuan.agent.api.ReadTool;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.trade.api.OpsOrderApi;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.SellerOrderRowView;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * {@code orders.search}：经 trade {@link OpsOrderApi#search}（平台 SPI 计划 N3 步骤 2）。只按订单号、父单号、状态、下单时间筛选（不提供按买家或邮箱查询），
 * 每页最多 50 条；行里不给买家标识（掩码后的邮箱 {@code j***@…} 也不给：它不再被邮箱规则识别，出口兜底拦不住）。
 */
@Component
class OrderSearchTool implements ReadTool<OrderSearchTool.Query, OrderSearchTool.Output> {

    static final int MAX_SIZE = 50;

    private final OpsOrderApi orders;

    OrderSearchTool(OpsOrderApi orders) {
        this.orders = orders;
    }

    record Query(
            String orderNo,
            String parentOrderNo,
            List<String> statuses,
            Instant createdFrom,
            Instant createdTo,
            Integer page,
            Integer size) {}

    record Row(
            String orderNo,
            String parentOrderNo,
            String status,
            String bizCode,
            int itemCount,
            ToolViews.Amount payAmount,
            Instant createdAt,
            Instant paidAt,
            Instant promisedShipBy) {}

    record Output(List<Row> items, long total, int page, int size) {}

    @Override
    public String name() {
        return "orders.search";
    }

    @Override
    public String description() {
        return "Search orders by order number, status and creation time (UTC). Returns status, item count and amount; no buyer details.";
    }

    @Override
    public String inputSchema() {
        return """
                {"type":"object","properties":{"orderNo":{"type":"string"},"parentOrderNo":{"type":"string"},\
                "statuses":{"type":"array","items":{"type":"string"}},"createdFrom":{"type":"string","format":"date-time"},\
                "createdTo":{"type":"string","format":"date-time"},"page":{"type":"integer","minimum":1},\
                "size":{"type":"integer","minimum":1,"maximum":50}},"additionalProperties":false}""";
    }

    @Override
    public Class<Query> queryType() {
        return Query.class;
    }

    @Override
    public Output run(Query q, BizContext biz) {
        List<OrderStatus> statuses = ToolInputs.enums(q.statuses(), OrderStatus::valueOf);
        PageQuery page = new PageQuery(ToolViews.page(q.page()), ToolViews.size(q.size(), 20, MAX_SIZE));
        PageResult<SellerOrderRowView> r = orders.search(new OpsOrderApi.OpsOrderQuery(
                blankToNull(q.orderNo()),
                blankToNull(q.parentOrderNo()),
                null,
                null,
                statuses == null ? null : new HashSet<>(statuses),
                q.createdFrom(),
                q.createdTo(),
                page));
        return new Output(
                r.items().stream()
                        .map(o -> new Row(
                                o.orderNo(),
                                o.parentOrderNo(),
                                o.status() == null ? null : o.status().name(),
                                o.bizCode(),
                                o.itemCount(),
                                ToolViews.amount(o.payAmount()),
                                o.createdAt(),
                                o.paidAt(),
                                o.promisedShipBy()))
                        .toList(),
                r.total(),
                r.page(),
                r.size());
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
