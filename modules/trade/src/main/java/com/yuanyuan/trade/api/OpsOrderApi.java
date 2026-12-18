package com.yuanyuan.trade.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * 管理后台：运营视角的订单（交易“服务接口”OpsOrderApi；调用方 web-admin，需相应权限点）。
 * 迭代 2：search、detail、logs。迭代 3 追加 forceClose、cancelByOps（客服代取消）、completeByOps、postponeCompletion、changeAddressByOps
 * （default 方法，实现随切片 4；写操作由 web-admin 与 AuditApi 同一事务记审计，变更 iteration-3 #23）。
 */
public interface OpsOrderApi {

    PageResult<SellerOrderRowView> search(OpsOrderQuery query);

    OrderDetailView detail(String orderNo);

    /** 子单状态日志（order_log）。 */
    List<OrderLogView> logs(String orderNo);

    /**
     * @param product 按商品筛选（D3）：纯数字匹配订单行 offerId / productId，否则按订单行标题包含（不区分大小写）；空为不限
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
            PageQuery page,
            String product) {

        /** 不按商品筛选（后台验收 2026-12-18 D3 追加 product 前的签名）。 */
        public OpsOrderQuery(
                String orderNo,
                String parentOrderNo,
                Long userId,
                String email,
                Set<OrderStatus> statuses,
                Instant createdFrom,
                Instant createdTo,
                PageQuery page) {
            this(orderNo, parentOrderNo, userId, email, statuses, createdFrom, createdTo, page, null);
        }
    }

    /** @param event OrderTrigger 名称 */
    record OrderLogView(
            String event,
            OrderStatus from,
            OrderStatus to,
            OperatorType operatorType,
            Long operatorId,
            String remark,
            Instant at) {}

    // ---------------- 迭代 3 追加 ----------------

    /** 强制关单：仅待支付（先 tryClose），reason 必填；reason = OPS_CLOSE。 */
    default void forceClose(long opsId, String orderNo, String reason) {
        throw new UnsupportedOperationException("iteration 3 contract, not implemented yet");
    }

    /** 客服代取消（已付款未出库，规则同买家申请取消）：发 OrderCancelRequested（OPS_CANCEL），售后建系统单拦截后退款；reason 必填。 */
    default void cancelByOps(long opsId, String orderNo, String reason) {
        throw new UnsupportedOperationException("iteration 3 contract, not implemented yet");
    }

    /** 运营代为完成（complete_type = OPS），与自动完成走同一个条件更新；存在未解除的暂停原因时拒绝。 */
    default void completeByOps(long opsId, String orderNo, String reason) {
        throw new UnsupportedOperationException("iteration 3 contract, not implemented yet");
    }

    /** 物流异常时手动延后完成：auto_complete_at 顺延 d。 */
    default void postponeCompletion(long opsId, String orderNo, Duration d, String reason) {
        throw new UnsupportedOperationException("iteration 3 contract, not implemented yet");
    }

    /** 客服代改地址：规则同买家自助（付款后、全部子单未出库、费用不增加、每单最多 2 次），记原因与审计；requestId 幂等。 */
    default BuyerOrderApi.AddressChangeResult changeAddressByOps(ChangeAddressByOpsCommand cmd) {
        throw new UnsupportedOperationException("iteration 3 contract, not implemented yet");
    }

    /**
     * 客服代改地址试算（切片 4 追加，变更 iteration-3 #109）：规则与买家 previewAddressChange 相同，地址由运营录入（经履约地址校验补全分类）。
     */
    default BuyerOrderApi.AddressChangePreview previewAddressChangeByOps(
            String parentOrderNo, ReceiverSnapshot receiver) {
        throw new UnsupportedOperationException("iteration 3 contract, not implemented yet");
    }

    /** @param receiver 新收件信息（含明文个人信息，toString 已掩码） */
    // ---------------- phase1-closeout A13（iteration-4 #336）：内部备注与订单导出 ----------------

    /**
     * 追加内部备注（仅商家与平台可见，买家不可见）：1–1000 字符，只追加不修改；审计 trade.order.remark 与写入同一事务（审计只记长度，不记内容）。
     */
    default OrderRemarkView addRemark(long opsId, String orderNo, String content) {
        throw new UnsupportedOperationException("not implemented");
    }

    /** 子单的内部备注（按时间正序）。 */
    default List<OrderRemarkView> remarks(String orderNo) {
        throw new UnsupportedOperationException("not implemented");
    }

    /**
     * 按与 {@link #search} 相同的筛选导出订单行（同步，一期不建 order_export_task；设计“异步任务 + 24 小时链接”的偏差见 #336）。
     * 超过 maxRows 抛 COMMON_INVALID_ARGUMENT（请缩小时间范围）。买家标识掩码，收货地只给州与邮编前 3 位；明文导出不提供。
     */
    default List<OrderExportRow> export(OpsOrderQuery query, int maxRows) {
        throw new UnsupportedOperationException("not implemented");
    }

    record OrderRemarkView(long id, String orderNo, long operatorId, String content, Instant createdAt) {}

    /** 导出行：金额与报表同口径（子单金额字段，优惠为正数），时间 UTC。 */
    record OrderExportRow(
            String orderNo,
            String parentOrderNo,
            OrderStatus status,
            String buyerMasked,
            int itemCount,
            Money itemAmount,
            Money discount,
            Money freight,
            Money shippingDiscount,
            Money tax,
            Money regulatoryFee,
            Money payAmount,
            Money refundedAmount,
            String shipToState,
            String shipToZip3,
            Instant createdAt,
            Instant paidAt,
            Instant shippedAt,
            Instant deliveredAt,
            Instant closedAt) {}

    record ChangeAddressByOpsCommand(
            String requestId,
            long opsId,
            String parentOrderNo,
            ReceiverSnapshot receiver,
            int expectedVersion,
            String reason) {}
}
