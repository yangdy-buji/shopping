package com.yuanyuan.trade.api;

import java.time.Instant;
import java.util.List;

/**
 * 下单后追加的订单标（调用方 web-admin；专题“模型扩展与打标”§5，变更 iteration-5 #356）：风控复核、加急、客服关注等。
 * 下单快照在 order_item 上，不在这里。父单与子单的当前标签物化到 parent_order.tags / trade_order.tags。撤销保留记录（status = REVOKED）。
 * 审计由调用方与写入同一事务记录。
 */
public interface OrderTagApi {

    String PARENT_ORDER = "PARENT_ORDER";
    String ORDER = "ORDER";
    String ORDER_ITEM = "ORDER_ITEM";

    /** @param source OPS / SYSTEM */
    void tag(
            String entityType,
            String entityNo,
            String code,
            String value,
            String source,
            String sourceRef,
            long operatorId);

    void untag(String entityType, String entityNo, String code, long operatorId);

    /** 含已撤销的记录。 */
    List<OrderTagView> list(String entityType, String entityNo);

    long countActiveByCode(String code);

    record OrderTagView(
            String entityType,
            String entityNo,
            String code,
            String value,
            String source,
            String sourceRef,
            String status,
            long createdBy,
            Long revokedBy,
            Instant updatedAt) {}
}
