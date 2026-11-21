package com.yuanyuan.supply.api;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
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
 *
 * <p>成本暂停工单（{@link #COST_PAUSED}，平台 SPI S10）：{@code RETRY} = 恢复货源（清除绑定暂停、立即按最近一次货源库存重算虚拟仓可售），
 * offer 不自动上架，由运营沿现有上架接口重新上架；{@code CLOSE} = 不再用该货源（暂停保留，重新绑定时清除）。
 */
public interface SupplyExceptionApi {

    String OPEN = "OPEN";
    String CLAIMED = "CLAIMED";
    String RESOLVED = "RESOLVED";

    /** 工单类型：货源成本上涨超过 supply.cost.pause-threshold，货源已暂停（S10）。对象类型 {@link #REF_VARIANT}。 */
    String COST_PAUSED = "COST_PAUSED";

    /** 对象类型：货源变体（supply_source_variant.id）。 */
    String REF_VARIANT = "VARIANT";

    /**
     * @param status 可空
     * @param type 可空
     */
    List<ExceptionView> list(String status, String type, int limit);

    ExceptionView get(long exceptionId);

    /** 认领（已被别人认领时改为自己）；已处理的报 SUP_EXCEPTION_STATUS。 */
    ExceptionView claim(long exceptionId, int expectedVersion, long operatorId);

    ExceptionView resolve(ResolveCommand cmd);

    /**
     * 成本暂停的运营工单（S10，platform-spi #317）：商品模块收到 {@code SupplierCostChanged(paused = true)}、判定完 offer 是否下架后调用，
     * 在调用方事务里开 COST_PAUSED 工单（对象 VARIANT:货源变体 id）；同一变体已有未结工单时不再开。详情写成本变化与各 offer 的现价、建议价、
     * 是否已下架（不含个人信息，超过 500 字截断）。
     *
     * @return 是否新开
     */
    boolean reportCostPause(CostPauseReport report);

    enum Action {
        RETRY,
        SWITCH_SOURCE,
        CLOSE
    }

    /**
     * @param oldCost 变化前成本
     * @param changeRatio (新 − 旧) / 旧
     * @param offers 经该货源绑定的 offer
     */
    record CostPauseReport(
            long supplierId,
            long sourceVariantId,
            String extVariantId,
            Money oldCost,
            Money newCost,
            BigDecimal changeRatio,
            List<OfferCostImpact> offers) {

        public CostPauseReport {
            offers = offers == null ? List.of() : List.copyOf(offers);
        }
    }

    /**
     * @param currentPrice 现行常规价，没有有效价时为空
     * @param suggestedPrice 建议售价（保持原加价倍数），现价为空时为空
     * @param offShelf 本次是否已下架（没有其他可售来源）
     */
    record OfferCostImpact(long offerId, Money currentPrice, Money suggestedPrice, boolean offShelf) {}

    /** @param interceptSucceeded 只对 CANCEL_INTERCEPT 的 CLOSE，其余为空 */
    record ResolveCommand(
            long exceptionId,
            int expectedVersion,
            Action action,
            String note,
            Boolean interceptSucceeded,
            long operatorId) {}

    /**
     * @param refType PO / INBOX / CONNECTION / SHIPMENT / CANCEL / BINDING / VARIANT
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
