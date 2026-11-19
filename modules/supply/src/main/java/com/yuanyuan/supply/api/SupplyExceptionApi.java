package com.yuanyuan.supply.api;

import java.time.Instant;
import java.util.List;

/**
 * 供应链异常工单（管理后台 S8 经 web-admin 调用，动作写审计由调用方做）：列表、认领、处理。
 *
 * <p>处理动作：
 * <ul>
 *   <li>{@code RETRY}：重试——需人工的采购单回到提交中（「继续」边），停在提交循环外的（价格超限、付款失败、待充值、取消等待）立即重新排期；
 *       失败的收件重新消费；连接类工单把连接健康置回 UNKNOWN。
 *   <li>{@code SWITCH_SOURCE}：换源——采购单作废（需人工 / 待付款 / 待充值沿允许的边到 CANCELLED），排除已用过的绑定后为同一发货单路由下一张；
 *       没有可换的发 PurchaseOrderFailed。只对未受理的采购单。
 *   <li>{@code CLOSE}：关闭并说明；人工拦截工单（CANCEL_INTERCEPT）关闭时必须给出拦截结果 {@code interceptSucceeded}：成功则采购单取消、
 *       取消请求成功，失败则取消请求失败，并发 PurchaseOrderCancelResolved。
 * </ul>
 */
public interface SupplyExceptionApi {

    String OPEN = "OPEN";
    String CLAIMED = "CLAIMED";
    String RESOLVED = "RESOLVED";

    /**
     * @param status 可空
     * @param type 可空
     */
    List<ExceptionView> list(String status, String type, int limit);

    ExceptionView get(long exceptionId);

    /** 认领（已被别人认领时改为自己）；已处理的报 SUP_EXCEPTION_STATUS。 */
    ExceptionView claim(long exceptionId, int expectedVersion, long operatorId);

    ExceptionView resolve(ResolveCommand cmd);

    enum Action {
        RETRY,
        SWITCH_SOURCE,
        CLOSE
    }

    /** @param interceptSucceeded 只对 CANCEL_INTERCEPT 的 CLOSE，其余为空 */
    record ResolveCommand(
            long exceptionId,
            int expectedVersion,
            Action action,
            String note,
            Boolean interceptSucceeded,
            long operatorId) {}

    /**
     * @param refType PO / INBOX / CONNECTION / SHIPMENT / CANCEL / BINDING
     * @param refId 采购单号、收件 id、连接 id 等（不含个人信息）
     */
    record ExceptionView(
            long id,
            long supplierId,
            String type,
            String refType,
            String refId,
            String reasonCode,
            String detail,
            Long assignee,
            String status,
            String resolution,
            String resolveNote,
            Instant slaDueAt,
            Long resolvedBy,
            Instant resolvedAt,
            int version,
            Instant createdAt) {}
}
