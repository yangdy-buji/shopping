package com.yuanyuan.trade.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.model.FulfillmentType;
import java.time.Instant;
import java.util.Set;

/**
 * 管理后台：自营卖家视角的订单（交易“服务接口”SellerOrderApi；调用方 web-admin，sellerId 由接口层填入，一期固定 1；二期即商家端）。
 * 迭代 2：list、detail（管理后台订单查询）。addRemark、导出、待办计数随迭代 3。
 */
public interface SellerOrderApi {

    PageResult<SellerOrderRowView> list(SellerOrderQuery query);

    /** 不属于该卖家时 TRADE_ORDER_NOT_FOUND。receiver 由接口层按权限掩码。 */
    OrderDetailView detail(long sellerId, String orderNo);

    /**
     * @param keyword 订单号 / 父单号精确匹配
     * @param warehouseId 迭代 2 多仓：按发货仓筛选（取库存分配，可空）
     */
    record SellerOrderQuery(
            long sellerId,
            Set<OrderStatus> statuses,
            FulfillmentType fulfillmentType,
            Long warehouseId,
            Instant createdFrom,
            Instant createdTo,
            String keyword,
            PageQuery page) {}
}
