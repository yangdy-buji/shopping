package com.yuanyuan.trade.application.order;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.trade.api.CloseReason;
import com.yuanyuan.trade.api.OperatorType;
import com.yuanyuan.trade.api.OpsOrderApi;
import com.yuanyuan.trade.api.OrderActionCodes;
import com.yuanyuan.trade.api.OrderActionPolicy;
import com.yuanyuan.trade.api.OrderDetailView;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.api.SellerOrderApi;
import com.yuanyuan.trade.api.SellerOrderRowView;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.api.Viewer;
import com.yuanyuan.trade.application.address.AddressChangeService;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.OrderLogRow;
import com.yuanyuan.trade.infrastructure.OrderRemarkMapper;
import com.yuanyuan.trade.infrastructure.OrderRemarkRow;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeJson;
import com.yuanyuan.trade.infrastructure.TradeOrderMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import com.yuanyuan.user.api.AuditApi;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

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

    /**
     * 按订单号筛选（变更 iteration-5 #1075）：父单号、子单号同一个入口，按前缀判断。
     *
     * <ul>
     *   <li>纯数字（至少 4 位）：子单号或父单号以它结尾；前置通配用不上索引，会扫订单表，量大后再给尾号加索引列
     *   <li>S / P + 至少 4 位、不完整的数字：子单号 / 父单号以它开头（如 S261230 为当天的订单）
     *   <li>其他 S / P 开头：完整匹配子单号 / 父单号（现行 12 位数字，2026-12-26 之前的旧号 21 位数字）
     *   <li>都不是：完整匹配子单号或父单号
     * </ul>
     */
    static void orderNo(QueryWrapper<TradeOrderRow> q, String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return;
        }
        String k = keyword.strip().toUpperCase(Locale.ROOT);
        if (k.matches("\\d{4,}")) {
            q.and(w -> w.likeLeft("order_no", k).or().likeLeft("parent_order_no", k));
            return;
        }
        if (!k.startsWith("S") && !k.startsWith("P")) {
            q.and(w -> w.eq("order_no", k).or().eq("parent_order_no", k));
            return;
        }
        String column = k.startsWith("P") ? "parent_order_no" : "order_no";
        if (k.matches("[SP](\\d{4,11}|\\d{13,20})")) {
            q.likeRight(column, k);
        } else {
            q.eq(column, k);
        }
    }

    static void statuses(QueryWrapper<TradeOrderRow> q, Set<OrderStatus> statuses) {
        if (statuses != null && !statuses.isEmpty()) {
            q.in("status", statuses.stream().map(Enum::name).toList());
        }
    }

    /**
     * 按商品筛选（后台验收 2026-12-18 D3）：纯数字匹配订单行 offer_id / product_id，否则按订单行标题包含（LIKE 转义 % _ \\）。
     * order_item 是本模块的表，子查询不跨模块。
     */
    static void product(QueryWrapper<TradeOrderRow> q, String product) {
        if (product == null || product.isBlank()) {
            return;
        }
        String p = product.strip();
        if (p.matches("\\d{1,18}")) {
            long id = Long.parseLong(p);
            q.apply("order_no IN (SELECT order_no FROM order_item WHERE offer_id = {0} OR product_id = {0})", id);
        } else {
            String like = "%" + p.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            q.apply("order_no IN (SELECT order_no FROM order_item WHERE title LIKE {0})", like);
        }
    }

    /** 按生效的订单标筛选（变更 iteration-5 #1056）：标签打在子单或其父单上都算。 */
    static void tag(QueryWrapper<TradeOrderRow> q, String code) {
        if (code == null || code.isBlank()) {
            return;
        }
        String c = code.strip();
        q.and(w -> w.apply(
                        "order_no IN (SELECT entity_no FROM order_tag WHERE tag_code = {0} AND status = 'ACTIVE' AND entity_type = 'ORDER')",
                        c)
                .or()
                .apply(
                        "parent_order_no IN (SELECT entity_no FROM order_tag WHERE tag_code = {0} AND status = 'ACTIVE' AND entity_type = 'PARENT_ORDER')",
                        c));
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
        List<OrderItemRow> goods = orders
                .itemsOf(rows.stream().map(o -> o.orderNo).toList())
                .stream()
                .filter(i -> "GOODS".equals(i.itemType))
                .toList();
        Map<String, Long> counts =
                goods.stream().collect(Collectors.groupingBy((OrderItemRow i) -> i.orderNo, Collectors.counting()));
        // 商品摘要：每个子单第一个商品行（按行 id）的标题（D3）
        Map<String, String> summaries = goods.stream()
                .sorted(java.util.Comparator.comparingLong((OrderItemRow i) -> i.itemId))
                .collect(Collectors.toMap(i -> i.orderNo, i -> i.title, (a, b) -> a));
        return PageResult.of(
                rows.stream()
                        .map(o ->
                                views.row(o, counts.getOrDefault(o.orderNo, 0L).intValue(), summaries.get(o.orderNo)))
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
            if (query.fulfillmentType() != null) {
                q.eq("fulfillment_type", query.fulfillmentType().name());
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
        private final OrderActionPolicy policy;
        private final OrderCloseService closer;
        private final OrderCancelService cancels;
        private final OrderCompletionService completion;
        private final AddressChangeService addresses;
        private final AuditApi audit;
        private final TransactionTemplate tx;
        private final Clock clock;
        private final OrderRemarkMapper remarks;
        private final IdGenerator ids;

        OpsOrderService(
                TradeOrderMapper mapper,
                OrderLines orders,
                OrderViews views,
                OrderActionPolicy policy,
                OrderCloseService closer,
                OrderCancelService cancels,
                OrderCompletionService completion,
                AddressChangeService addresses,
                AuditApi audit,
                TransactionTemplate tx,
                Clock clock,
                OrderRemarkMapper remarks,
                IdGenerator ids) {
            this.remarks = remarks;
            this.ids = ids;
            this.mapper = mapper;
            this.orders = orders;
            this.views = views;
            this.policy = policy;
            this.closer = closer;
            this.cancels = cancels;
            this.completion = completion;
            this.addresses = addresses;
            this.audit = audit;
            this.tx = tx;
            this.clock = clock;
        }

        // ------------------------------------------------ 迭代 3 运营操作（判定与按钮同一 OrderActionPolicy；审计与本地变更同一事务）

        @Override
        public void forceClose(long opsId, String orderNo, String reason) {
            requireReason(reason);
            TradeOrderRow o = orders.requireOrder(orderNo);
            ParentOrderRow p = orders.parent(o.parentOrderNo);
            policy.check(OrderActionCodes.FORCE_CLOSE, views.context(o, p, false), Viewer.OPS, clock.instant());
            OrderCloseService.Result r = closer.close(
                    o.parentOrderNo,
                    CloseReason.OPS_CLOSE,
                    OperatorType.OPS,
                    opsId,
                    () -> audit(opsId, o, "trade.order.force_close", reason, Map.of("parentOrderNo", o.parentOrderNo)));
            if (r != OrderCloseService.Result.CLOSED && r != OrderCloseService.Result.ALREADY_DONE) {
                throw new BizException(TradeError.TRADE_PAYMENT_IN_PROGRESS);
            }
        }

        @Override
        public void cancelByOps(long opsId, String orderNo, String reason) {
            requireReason(reason);
            cancels.requestCancel(orders.requireOrder(orderNo), OperatorType.OPS, opsId, reason);
        }

        @Override
        public void completeByOps(long opsId, String orderNo, String reason) {
            requireReason(reason);
            tx.executeWithoutResult(s -> {
                TradeOrderRow o = orders.requireOrder(orderNo);
                policy.check(
                        OrderActionCodes.COMPLETE_BY_OPS,
                        views.context(o, orders.parent(o.parentOrderNo), false),
                        Viewer.OPS,
                        clock.instant());
                if (!completion.completeByOps(o, opsId, reason)) {
                    throw new BizException(
                            TradeError.TRADE_ACTION_NOT_ALLOWED,
                            MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "completionOnHold"));
                }
                audit(opsId, o, "trade.order.complete_by_ops", reason, Map.of());
            });
        }

        @Override
        public void postponeCompletion(long opsId, String orderNo, Duration d, String reason) {
            requireReason(reason);
            if (d == null || d.isNegative() || d.isZero() || d.compareTo(Duration.ofDays(30)) > 0) {
                throw new BizException(
                        TradeError.TRADE_ACTION_NOT_ALLOWED,
                        MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "postponeRange"));
            }
            tx.executeWithoutResult(s -> {
                TradeOrderRow o = orders.requireOrder(orderNo);
                policy.check(
                        OrderActionCodes.POSTPONE_COMPLETION,
                        views.context(o, orders.parent(o.parentOrderNo), false),
                        Viewer.OPS,
                        clock.instant());
                java.time.Instant at = completion.postpone(o, opsId, d, reason);
                if (at == null) {
                    throw new BizException(TradeError.TRADE_STATUS_INVALID);
                }
                audit(opsId, o, "trade.order.postpone_completion", reason, Map.of("autoCompleteAt", at.toString()));
            });
        }

        @Override
        public com.yuanyuan.trade.api.BuyerOrderApi.AddressChangePreview previewAddressChangeByOps(
                String parentOrderNo, com.yuanyuan.trade.api.ReceiverSnapshot receiver) {
            return addresses.previewForOps(parentOrderNo, receiver);
        }

        @Override
        public com.yuanyuan.trade.api.BuyerOrderApi.AddressChangeResult changeAddressByOps(
                ChangeAddressByOpsCommand cmd) {
            return addresses.changeByOps(cmd);
        }

        private void audit(long opsId, TradeOrderRow o, String action, String reason, Map<String, Object> detail) {
            audit.record(new AuditApi.AuditRecordCommand(
                    null,
                    "ADMIN",
                    opsId,
                    o.sellerId,
                    action,
                    "ORDER",
                    o.orderNo,
                    new java.util.LinkedHashMap<>(detail),
                    reason,
                    null));
        }

        private static void requireReason(String reason) {
            if (reason == null || reason.isBlank()) {
                throw new BizException(
                        TradeError.TRADE_ACTION_NOT_ALLOWED,
                        MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "reasonRequired"));
            }
        }

        // ------------------------------------------------ 内部备注与导出（phase1-closeout A13，iteration-4 #336）

        static final int REMARK_MAX = 1000;
        static final int EXPORT_PAGE = 500;

        @Override
        public OrderRemarkView addRemark(long opsId, String orderNo, String content) {
            String text = content == null ? "" : content.strip();
            if (text.isEmpty() || text.length() > REMARK_MAX) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "trade.remarkLength", REMARK_MAX));
            }
            return tx.execute(s -> {
                TradeOrderRow o = orders.requireOrder(orderNo);
                OrderRemarkRow r = new OrderRemarkRow();
                r.id = ids.nextId();
                r.orderNo = o.orderNo;
                r.sellerId = o.sellerId;
                r.operatorId = opsId;
                r.content = text;
                r.createdAt = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
                remarks.insert(r);
                // 备注可能含个人信息：审计只记长度
                audit(opsId, o, "trade.order.remark", null, Map.of("length", text.length()));
                return remarkView(r);
            });
        }

        @Override
        public List<OrderRemarkView> remarks(String orderNo) {
            orders.requireOrder(orderNo);
            return remarks
                    .selectList(new QueryWrapper<OrderRemarkRow>()
                            .eq("order_no", orderNo)
                            .orderByAsc("created_at")
                            .orderByAsc("id"))
                    .stream()
                    .map(OpsOrderService::remarkView)
                    .toList();
        }

        static OrderRemarkView remarkView(OrderRemarkRow r) {
            return new OrderRemarkView(r.id, r.orderNo, r.operatorId, r.content, r.createdAt.toInstant(ZoneOffset.UTC));
        }

        @Override
        public List<OrderExportRow> export(OpsOrderQuery requested, int maxRows) {
            // 固定上界（下单时间 ≤ 开始导出时刻）：导出过程中新落的单不进入结果，OFFSET 分页不会因新行前插而重复或漏行
            Instant cap = clock.instant();
            OpsOrderQuery query = new OpsOrderQuery(
                    requested.orderNo(),
                    requested.parentOrderNo(),
                    requested.userId(),
                    requested.email(),
                    requested.statuses(),
                    requested.createdFrom(),
                    requested.createdTo() == null || requested.createdTo().isAfter(cap) ? cap : requested.createdTo(),
                    requested.page(),
                    requested.product(),
                    requested.tag(),
                    requested.sellerId());
            QueryWrapper<TradeOrderRow> count = filter(query);
            long total = mapper.selectCount(count);
            if (total > maxRows) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "trade.exportTooLarge", maxRows));
            }
            List<OrderExportRow> out = new java.util.ArrayList<>();
            for (int offset = 0; offset < total; offset += EXPORT_PAGE) {
                QueryWrapper<TradeOrderRow> q = filter(query);
                q.orderByDesc("created_at").orderByDesc("id").last("LIMIT " + EXPORT_PAGE + " OFFSET " + offset);
                List<TradeOrderRow> rows = mapper.selectList(q);
                if (rows.isEmpty()) {
                    break;
                }
                Map<String, Long> counts = orders
                        .itemsOf(rows.stream().map(o -> o.orderNo).toList())
                        .stream()
                        .filter(i -> "GOODS".equals(i.itemType))
                        .collect(Collectors.groupingBy((OrderItemRow i) -> i.orderNo, Collectors.counting()));
                for (TradeOrderRow o : rows) {
                    out.add(exportRow(o, counts.getOrDefault(o.orderNo, 0L).intValue()));
                }
            }
            return out;
        }

        OrderExportRow exportRow(TradeOrderRow o, int itemCount) {
            SellerOrderRowView v = views.row(o, itemCount);
            ReceiverSnapshot r = TradeJson.read(o.receiverSnapshot, ReceiverSnapshot.class);
            String zip3 = r == null || r.zip() == null || r.zip().length() < 3
                    ? null
                    : r.zip().substring(0, 3);
            return new OrderExportRow(
                    o.orderNo,
                    o.parentOrderNo,
                    OrderStatus.valueOf(o.status),
                    v.buyerMasked(),
                    itemCount,
                    money(o.itemAmount),
                    money(o.discountAmount),
                    money(o.freightAmount),
                    money(o.shippingDiscountAmount),
                    money(o.taxAmount),
                    money(o.regulatoryFeeAmount),
                    money(o.payAmount),
                    money(o.refundedAmount),
                    r == null ? null : r.state(),
                    zip3,
                    OrderViews.instant(o.createdAt),
                    OrderViews.instant(o.paidAt),
                    OrderViews.instant(o.shippedAt),
                    OrderViews.instant(o.deliveredAt),
                    OrderViews.instant(o.closedAt));
        }

        private static Money money(java.math.BigDecimal v) {
            return Money.of(v == null ? java.math.BigDecimal.ZERO : v, SiteContext.currency());
        }

        private static QueryWrapper<TradeOrderRow> filter(OpsOrderQuery query) {
            QueryWrapper<TradeOrderRow> q = new QueryWrapper<>();
            AdminOrderServices.orderNo(q, query.orderNo());
            if (query.parentOrderNo() != null && !query.parentOrderNo().isBlank()) {
                q.eq("parent_order_no", query.parentOrderNo().trim());
            }
            if (query.userId() != null) {
                q.eq("user_id", query.userId());
            }
            statuses(q, query.statuses());
            timeRange(q, query.createdFrom(), query.createdTo());
            product(q, query.product());
            tag(q, query.tag());
            if (query.sellerId() != null) {
                q.eq("seller_id", query.sellerId());
            }
            return q;
        }

        /** email 由 web-admin 经用户模块解析为 userId 后再传，交易忽略（变更 #26）。 */
        @Override
        public PageResult<SellerOrderRowView> search(OpsOrderQuery query) {
            QueryWrapper<TradeOrderRow> q = filter(query);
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
