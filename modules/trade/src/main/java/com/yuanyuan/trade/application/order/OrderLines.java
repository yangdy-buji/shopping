package com.yuanyuan.trade.application.order;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.infrastructure.AmountDetailMapper;
import com.yuanyuan.trade.infrastructure.AmountDetailRow;
import com.yuanyuan.trade.infrastructure.OrderItemMapper;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.OrderLogMapper;
import com.yuanyuan.trade.infrastructure.OrderLogRow;
import com.yuanyuan.trade.infrastructure.ParentOrderMapper;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeOrderMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 订单读写的公共查询（父单、子单、订单行、明细、日志）。 */
@Component
public class OrderLines {

    private final ParentOrderMapper parents;
    private final TradeOrderMapper orders;
    private final OrderItemMapper items;
    private final AmountDetailMapper details;
    private final OrderLogMapper logs;
    private final IdGenerator ids;

    OrderLines(
            ParentOrderMapper parents,
            TradeOrderMapper orders,
            OrderItemMapper items,
            AmountDetailMapper details,
            OrderLogMapper logs,
            IdGenerator ids) {
        this.parents = parents;
        this.orders = orders;
        this.items = items;
        this.details = details;
        this.logs = logs;
        this.ids = ids;
    }

    public ParentOrderRow parent(String parentOrderNo) {
        return parents.selectOne(new QueryWrapper<ParentOrderRow>().eq("parent_order_no", parentOrderNo));
    }

    public ParentOrderRow parentByToken(String submitToken) {
        return parents.selectOne(new QueryWrapper<ParentOrderRow>().eq("submit_token", submitToken));
    }

    public List<TradeOrderRow> ordersOf(String parentOrderNo) {
        return orders.selectList(new QueryWrapper<TradeOrderRow>()
                .eq("parent_order_no", parentOrderNo)
                .orderByAsc("id"));
    }

    /** 多个父单的子单（一条 SQL），按父单号分组、组内按 id 升序。 */
    public Map<String, List<TradeOrderRow>> ordersOfParents(java.util.Collection<String> parentOrderNos) {
        if (parentOrderNos.isEmpty()) {
            return Map.of();
        }
        return orders
                .selectList(new QueryWrapper<TradeOrderRow>()
                        .in("parent_order_no", new java.util.LinkedHashSet<>(parentOrderNos))
                        .orderByAsc("id"))
                .stream()
                .collect(java.util.stream.Collectors.groupingBy(
                        o -> o.parentOrderNo, java.util.LinkedHashMap::new, java.util.stream.Collectors.toList()));
    }

    /** 多个父单（一条 SQL），按父单号。 */
    public Map<String, ParentOrderRow> parents(java.util.Collection<String> parentOrderNos) {
        if (parentOrderNos.isEmpty()) {
            return Map.of();
        }
        Map<String, ParentOrderRow> out = new java.util.HashMap<>();
        parents.selectList(new QueryWrapper<ParentOrderRow>()
                        .in("parent_order_no", new java.util.LinkedHashSet<>(parentOrderNos)))
                .forEach(p -> out.put(p.parentOrderNo, p));
        return out;
    }

    public TradeOrderRow order(String orderNo) {
        return orders.selectOne(new QueryWrapper<TradeOrderRow>().eq("order_no", orderNo));
    }

    public TradeOrderRow requireOrder(String orderNo) {
        TradeOrderRow o = order(orderNo);
        if (o == null) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
        return o;
    }

    public List<OrderItemRow> itemsOf(String orderNo) {
        return items.selectList(
                new QueryWrapper<OrderItemRow>().eq("order_no", orderNo).orderByAsc("item_id"));
    }

    /** 行 id → 下单时的商品图（只查 item_id、image 两列；没有图的行不在结果里）。 */
    public java.util.Map<Long, String> itemImages(java.util.Collection<Long> itemIds) {
        if (itemIds == null || itemIds.isEmpty()) {
            return java.util.Map.of();
        }
        java.util.Map<Long, String> out = new java.util.HashMap<>();
        for (OrderItemRow r : items.selectList(new QueryWrapper<OrderItemRow>()
                .select("item_id", "image")
                .in("item_id", new java.util.LinkedHashSet<>(itemIds)))) {
            if (r.image != null && !r.image.isBlank()) {
                out.put(r.itemId, r.image);
            }
        }
        return out;
    }

    public List<OrderItemRow> itemsOf(List<String> orderNos) {
        if (orderNos.isEmpty()) {
            return List.of();
        }
        return items.selectList(
                new QueryWrapper<OrderItemRow>().in("order_no", orderNos).orderByAsc("item_id"));
    }

    public List<AmountDetailRow> detailsOf(String orderNo) {
        return details.selectList(
                new QueryWrapper<AmountDetailRow>().eq("order_no", orderNo).orderByAsc("id"));
    }

    public List<OrderLogRow> logsOf(String orderNo) {
        return logs.selectList(new QueryWrapper<OrderLogRow>()
                .eq("order_no", orderNo)
                .orderByAsc("created_at")
                .orderByAsc("id"));
    }

    public void log(
            String orderNo,
            String from,
            String to,
            String event,
            String operatorType,
            Long operatorId,
            String remark,
            LocalDateTime at) {
        OrderLogRow r = new OrderLogRow();
        r.id = ids.nextId();
        r.orderNo = orderNo;
        r.fromStatus = from;
        r.toStatus = to;
        r.event = event;
        r.operatorType = operatorType;
        r.operatorId = operatorId;
        r.remark = remark;
        r.createdAt = at;
        logs.insert(r);
    }
}
