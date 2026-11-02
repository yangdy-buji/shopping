package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleListQuery;
import com.yuanyuan.aftersale.api.AftersaleQueue;
import com.yuanyuan.aftersale.api.AftersaleSummaryView;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.OrderRow;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.util.List;

/** 列表查询（买家按 user_id、管理后台按 seller_id 与异常队列页签）。 */
final class AftersaleQueries {

    private AftersaleQueries() {}

    static PageResult<AftersaleSummaryView> search(
            AftersaleStore store,
            AftersaleViews views,
            Long userId,
            Long sellerId,
            AftersaleListQuery q,
            boolean internal) {
        PageQuery page = q == null || q.page() == null ? new PageQuery(1, 20) : q.page();
        List<String> statuses = q == null || q.statuses() == null
                ? List.of()
                : q.statuses().stream().map(Enum::name).toList();
        String type = q == null || q.type() == null ? null : q.type().name();
        String queue = !internal || q == null || q.queue() == null || q.queue() == AftersaleQueue.ALL
                ? null
                : q.queue().name();
        String orderNo = q == null || q.orderNo() == null || q.orderNo().isBlank()
                ? null
                : q.orderNo().trim();
        String keyword = q == null || q.keyword() == null || q.keyword().isBlank()
                ? null
                : q.keyword().trim();
        var from = q == null ? null : AftersaleSupport.utc(q.from());
        var to = q == null ? null : AftersaleSupport.utc(q.to());
        List<OrderRow> rows = store.orders.search(
                userId, sellerId, statuses, type, queue, orderNo, keyword, from, to, page.size(), page.offset());
        long total = store.orders.count(userId, sellerId, statuses, type, queue, orderNo, keyword, from, to);
        return PageResult.of(rows.stream().map(o -> views.summary(o, internal)).toList(), total, page);
    }
}
