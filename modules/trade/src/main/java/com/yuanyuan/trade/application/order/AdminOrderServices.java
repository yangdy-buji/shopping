package com.yuanyuan.trade.application.order;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.trade.api.OperatorType;
import com.yuanyuan.trade.api.OpsOrderApi;
import com.yuanyuan.trade.api.OrderDetailView;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.SellerOrderApi;
import com.yuanyuan.trade.api.SellerOrderRowView;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.api.Viewer;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.OrderLogRow;
import com.yuanyuan.trade.infrastructure.TradeOrderMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** 管理后台的订单查询：卖家视角（SellerOrderApi，sellerId 由接口层填入）与运营视角（OpsOrderApi，含子单状态日志）。 */
final class AdminOrderServices {

    private AdminOrderServices() {}

    static void timeRange(QueryWrapper<TradeOrderRow> q, Instant from, Instant to) {
        if (from != null) {
            q.ge("created_at", LocalDateTime.ofInstant(from, ZoneOffset.UTC));
        }
        if (to != null) {
            q.lt("created_at", LocalDateTime.ofInstant(to, ZoneOffset.UTC));
        }
    }

    static void statuses(QueryWrapper<TradeOrderRow> q, Set<OrderStatus> statuses) {
        if (statuses != null && !statuses.isEmpty()) {
            q.in("status", statuses.stream().map(Enum::name).toList());
        }
    }

    static PageResult<SellerOrderRowView> page(
            TradeOrderMapper mapper,
            OrderLines orders,
            OrderViews views,
            QueryWrapper<TradeOrderRow> q,
            PageQuery page) {
        PageQuery pq = page == null ? new PageQuery(1, 20) : page;
        long total = mapper.selectCount(q);
        q.orderByDesc("created_at").orderByDesc("id").last("LIMIT " + pq.size() + " OFFSET " + pq.offset());
        List<TradeOrderRow> rows = mapper.selectList(q);
        Map<String, Long> counts = orders
                .itemsOf(rows.stream().map(o -> o.orderNo).toList())
                .stream()
                .filter(i -> "GOODS".equals(i.itemType))
                .collect(Collectors.groupingBy((OrderItemRow i) -> i.orderNo, Collectors.counting()));
        return PageResult.of(
                rows.stream()
                        .map(o ->
                                views.row(o, counts.getOrDefault(o.orderNo, 0L).intValue()))
                        .toList(),
                total,
                pq);
    }

    @Service
    static class SellerOrderService implements SellerOrderApi {
        private final TradeOrderMapper mapper;
        private final OrderLines orders;
        private final OrderViews views;

        SellerOrderService(TradeOrderMapper mapper, OrderLines orders, OrderViews views) {
            this.mapper = mapper;
            this.orders = orders;
            this.views = views;
        }

        @Override
        public PageResult<SellerOrderRowView> list(SellerOrderQuery query) {
            QueryWrapper<TradeOrderRow> q = new QueryWrapper<TradeOrderRow>().eq("seller_id", query.sellerId());
            statuses(q, query.statuses());
            if (query.fulfillmentType() != null && !query.fulfillmentType().isBlank()) {
                q.eq("fulfillment_type", query.fulfillmentType());
            }
            if (query.warehouseId() != null) {
                q.eq("warehouse_id", query.warehouseId());
            }
            timeRange(q, query.createdFrom(), query.createdTo());
            if (query.keyword() != null && !query.keyword().isBlank()) {
                String k = query.keyword().trim();
                q.and(w -> w.eq("order_no", k).or().eq("parent_order_no", k));
            }
            return page(mapper, orders, views, q, query.page());
        }

        @Override
        public OrderDetailView detail(long sellerId, String orderNo) {
            TradeOrderRow o = orders.order(orderNo);
            if (o == null || o.sellerId != sellerId) {
                throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
            }
            return views.detail(o, orders.parent(o.parentOrderNo), Viewer.SELLER);
        }
    }

    @Service
    static class OpsOrderService implements OpsOrderApi {
        private final TradeOrderMapper mapper;
        private final OrderLines orders;
        private final OrderViews views;

        OpsOrderService(TradeOrderMapper mapper, OrderLines orders, OrderViews views) {
            this.mapper = mapper;
            this.orders = orders;
            this.views = views;
        }

        /** email 由 web-admin 经用户模块解析为 userId 后再传，交易忽略（变更 #26）。 */
        @Override
        public PageResult<SellerOrderRowView> search(OpsOrderQuery query) {
            QueryWrapper<TradeOrderRow> q = new QueryWrapper<>();
            if (query.orderNo() != null && !query.orderNo().isBlank()) {
                q.eq("order_no", query.orderNo().trim());
            }
            if (query.parentOrderNo() != null && !query.parentOrderNo().isBlank()) {
                q.eq("parent_order_no", query.parentOrderNo().trim());
            }
            if (query.userId() != null) {
                q.eq("user_id", query.userId());
            }
            statuses(q, query.statuses());
            timeRange(q, query.createdFrom(), query.createdTo());
            return page(mapper, orders, views, q, query.page());
        }

        @Override
        public OrderDetailView detail(String orderNo) {
            TradeOrderRow o = orders.requireOrder(orderNo);
            return views.detail(o, orders.parent(o.parentOrderNo), Viewer.OPS);
        }

        @Override
        public List<OrderLogView> logs(String orderNo) {
            orders.requireOrder(orderNo);
            return orders.logsOf(orderNo).stream().map(OpsOrderService::view).toList();
        }

        static OrderLogView view(OrderLogRow r) {
            return new OrderLogView(
                    r.event,
                    r.fromStatus == null ? null : OrderStatus.valueOf(r.fromStatus),
                    r.toStatus == null ? null : OrderStatus.valueOf(r.toStatus),
                    OperatorType.valueOf(r.operatorType),
                    r.operatorId,
                    r.remark,
                    r.createdAt.toInstant(ZoneOffset.UTC));
        }
    }
}
