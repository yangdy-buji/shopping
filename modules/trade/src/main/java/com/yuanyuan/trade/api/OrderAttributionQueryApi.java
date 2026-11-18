package com.yuanyuan.trade.api;

import java.util.List;
import java.util.Optional;

/**
 * 订单归因输入（平台 SPI 计划 K1，评审页 B10）：下单时随子单保存的匿名访客 id（{@code trade_order.ext_attrs["plat.anon_id"]}）。
 * 调用方：analytics（订阅 OrderPaid 后取；K3 问卷校验订单归属）。只读；不放进 {@link TradeInternalApi}（它只给售后）。
 */
public interface OrderAttributionQueryApi {

    /** 子单 ext_attrs 中的 {@code plat.anon_id} 键。系统写入（不经买家可填的子单参数白名单）。 */
    String ANON_ID_ATTR = "plat.anon_id";

    /** 子单保存的匿名访客 id；子单不存在或下单时没有匿名 id 为空。 */
    Optional<String> anonIdOf(String orderNo);

    /**
     * 子单所在父单的全部子单（平台 SPI 计划 K3：支付后问卷按父单问一次、答案写到每个子单，并校验订单本人与已支付）。子单不存在为空。
     */
    Optional<OrderGroup> groupOf(String orderNo);

    /**
     * @param userId 下单买家
     * @param orders 同一父单的全部子单（按子单号升序）
     */
    record OrderGroup(String parentOrderNo, long userId, List<SubOrder> orders) {}

    /** @param paid 已支付（paid_at 已写入；零元单“无需支付”同样写入，变更 iteration-5 #781） */
    record SubOrder(String orderNo, boolean paid) {}
}
