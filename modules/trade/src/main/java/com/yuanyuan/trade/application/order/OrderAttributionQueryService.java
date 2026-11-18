package com.yuanyuan.trade.application.order;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.trade.api.OrderAttributionQueryApi;
import com.yuanyuan.trade.infrastructure.TradeJson;
import com.yuanyuan.trade.infrastructure.TradeOrderMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 子单上的匿名访客 id（平台 SPI 计划 K1，变更 platform-spi #403）与同父单子单（K3，#421）。 */
@Service
class OrderAttributionQueryService implements OrderAttributionQueryApi {

    private final TradeOrderMapper orders;

    OrderAttributionQueryService(TradeOrderMapper orders) {
        this.orders = orders;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<String> anonIdOf(String orderNo) {
        if (orderNo == null || orderNo.isBlank()) {
            return Optional.empty();
        }
        TradeOrderRow o = orders.selectOne(new QueryWrapper<TradeOrderRow>()
                .select("order_no", "ext_attrs")
                .eq("order_no", orderNo));
        if (o == null || o.extAttrs == null) {
            return Optional.empty();
        }
        String v = TradeJson.readStringMap(o.extAttrs).get(ANON_ID_ATTR);
        return v == null || v.isBlank() ? Optional.empty() : Optional.of(v);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<OrderGroup> groupOf(String orderNo) {
        if (orderNo == null || orderNo.isBlank()) {
            return Optional.empty();
        }
        TradeOrderRow o = orders.selectOne(new QueryWrapper<TradeOrderRow>()
                .select("order_no", "parent_order_no", "user_id")
                .eq("order_no", orderNo));
        if (o == null || o.parentOrderNo == null || o.userId == null) {
            return Optional.empty();
        }
        List<SubOrder> subs = orders
                .selectList(new QueryWrapper<TradeOrderRow>()
                        .select("order_no", "paid_at")
                        .eq("parent_order_no", o.parentOrderNo)
                        .orderByAsc("order_no"))
                .stream()
                .map(r -> new SubOrder(r.orderNo, r.paidAt != null))
                .toList();
        return Optional.of(new OrderGroup(o.parentOrderNo, o.userId, subs));
    }
}
