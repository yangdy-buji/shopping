package com.yuanyuan.trade.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * 管理后台：运营视角的订单（交易“服务接口”OpsOrderApi；调用方 web-admin，需相应权限点）。
 * 迭代 2：search、detail、logs。forceClose、completeByOps、postponeCompletion、changeAddressByOps 随迭代 3。
 */
public interface OpsOrderApi {

    PageResult<SellerOrderRowView> search(OpsOrderQuery query);

    OrderDetailView detail(String orderNo);

    /** 子单状态日志（order_log）。 */
    List<OrderLogView> logs(String orderNo);

    /**
     * @param email 按买家邮箱查询：由 web-admin 经用户模块解析为 userId 后再传 userId（交易不存邮箱索引），此字段保留设计签名，交易忽略（变更 #26）
     */
    record OpsOrderQuery(
            String orderNo,
            String parentOrderNo,
            Long userId,
            String email,
            Set<OrderStatus> statuses,
            Instant createdFrom,
            Instant createdTo,
            PageQuery page) {}

    /** @param event OrderTrigger 名称 */
    record OrderLogView(
            String event,
            OrderStatus from,
            OrderStatus to,
            OperatorType operatorType,
            Long operatorId,
            String remark,
            Instant at) {}
}
