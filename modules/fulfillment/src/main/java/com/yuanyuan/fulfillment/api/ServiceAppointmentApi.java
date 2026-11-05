package com.yuanyuan.fulfillment.api;

import com.yuanyuan.common.Quantity;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 上门服务（履约与物流“上门服务履约”，专题“增值服务”；迭代 6 切片 6A）。交易：覆盖校验、时段查询与占用、关单释放；售后：工单暂停、取消、返工。
 * 设计的子包 api.service 并入 api（Modulith 的 NamedInterface 不含子包，变更 iteration-5 #120）；覆盖校验按服务类型而不是服务 offer（履约不依赖商品）。
 */
public interface ServiceAppointmentApi {

    /** 查询可约时段：按邮编 + 服务类型找可服务的服务方（区域 → 资质）并按“日期 × 时间窗”合并；无服务方返回空。 */
    List<SlotView> listSlots(ListSlotsQuery query);

    /**
     * 占用时段：expiresAt 为空时默认 15 分钟（结算页），提交订单时传 pay_deadline 与父单号。同一 checkoutToken + itemKey：同时段原地续期，
     * 换时段先释放旧占用；时段已满抛 FUL_SLOT_FULL。
     */
    SlotHoldView holdSlot(HoldSlotCommand cmd);

    /** 释放占用：放弃服务、换地址；只释放 HELD，幂等。 */
    void releaseSlot(String holdNo);

    /** 按父单号释放未转预订的全部占用：关单时调用，幂等。 */
    void releaseByOrder(String parentOrderNo);

    SlotHoldStatusView getHoldByOrder(String parentOrderNo);

    /** 校验服务覆盖（不占产能）：商品详情、购物车与结算判断该地址能否提供服务。 */
    CoverageView checkCoverage(CoverageQuery query);

    /** 售后：主商品退款时取消该行下未开工的工单并释放时段（幂等）；返回取消后的工单。 */
    List<WorkOrderView> cancelWorkOrders(CancelWorkOrdersCommand cmd);

    List<WorkOrderView> listByOrder(String orderNo);

    /** 工单；不存在返回 null。 */
    WorkOrderView getWorkOrder(String workOrderNo);

    /** 售后：主商品售后进行中暂停派单与技师端展示；不改状态，只置 hold_biz_no；未终态才生效，幂等。 */
    WorkOrderView holdWorkOrder(WorkOrderHoldCommand cmd);

    /** 售后关闭后恢复；只有同一 bizNo 能解除。 */
    WorkOrderView releaseWorkOrderHold(WorkOrderHoldCommand cmd);

    /** 售后：取消单张未开工工单（服务单独退款）；IN_PROGRESS / COMPLETED 返回 cancelled = false。 */
    CancelWorkOrderResult cancelWorkOrder(CancelWorkOrderCommand cmd);

    /** 主商品只退部分件数：工单不取消，上门件数减到还要服务的数量。 */
    WorkOrderView reduceWorkOrderQuantity(ReduceWorkOrderQuantityCommand cmd);

    /** 售后：已完成工单因质量问题免费返工；新工单 PENDING_SCHEDULE，redoOf 指向原单，原单保持 COMPLETED。幂等键 bizNo + workOrderNo。 */
    WorkOrderView createRedoWorkOrder(RedoWorkOrderCommand cmd);

    /** 送装一体：服务方到仓提货扫码，发货单出库（同步调库存 ship）；幂等键 deliveryNo。 */
    void confirmProviderPickup(String deliveryNo, long providerId);

    /**
     * 付款后改地址（专题“交易状态机与钱货一致性”§8.3）：更新未终结工单的服务地址；邮编变化且已约时段的，释放时段回到待预约（买家重新预约）。
     * 在交易改地址的事务内调用；覆盖校验由交易先调 {@link #checkCoverage}。
     */
    void updateServiceAddress(UpdateServiceAddressCommand cmd);

    /**
     * @param heldSlotId 调用方已占用的时段（结算页本人的占用，可空）：同一日期 × 时间窗优先展示它且可选，不被别的服务方替换，
     *     也不因为本人占满了最后一个名额显示为不可选（变更 iteration-5 #430）
     */
    record ListSlotsQuery(
            String zip,
            String state,
            String serviceType,
            Set<String> requiredLicenses,
            LocalDate from,
            int days,
            Long heldSlotId) {

        public ListSlotsQuery(
                String zip, String state, String serviceType, Set<String> requiredLicenses, LocalDate from, int days) {
            this(zip, state, serviceType, requiredLicenses, from, days, null);
        }
    }

    /** @param timeZone 服务地时区；start / end 是该时区的本地时间 */
    record SlotView(
            long slotId,
            long providerId,
            LocalDate date,
            String windowCode,
            LocalTime start,
            LocalTime end,
            String timeZone,
            boolean available) {}

    record HoldSlotCommand(
            String checkoutToken, String itemKey, long buyerId, long slotId, Instant expiresAt, String parentOrderNo) {}

    record SlotHoldView(
            String holdNo,
            long slotId,
            long providerId,
            LocalDate date,
            String windowCode,
            LocalTime start,
            LocalTime end,
            String timeZone,
            Instant expiresAt) {}

    /** @param status NONE / HELD / BOOKED / RELEASED */
    record SlotHoldStatusView(String parentOrderNo, String status, List<String> holdNos) {}

    record ServiceNeed(String serviceType, Set<String> requiredLicenses) {}

    record CoverageQuery(String zip, String state, List<ServiceNeed> needs) {}

    /** @param covered 服务类型 → 是否有可服务的服务方 */
    record CoverageView(Map<String, Boolean> covered) {
        public boolean covers(String serviceType) {
            return Boolean.TRUE.equals(covered.get(serviceType));
        }
    }

    record CancelWorkOrdersCommand(String orderNo, long parentItemId, String reason, String idempotencyKey) {}

    /** @param bizNo 售后单号 */
    record WorkOrderHoldCommand(String bizNo, String workOrderNo, String reason) {}

    record CancelWorkOrderCommand(String bizNo, String workOrderNo, String reason) {}

    /** @param quantity 还要服务的件数（只减不增） */
    record ReduceWorkOrderQuantityCommand(String bizNo, String workOrderNo, Quantity quantity) {}

    record CancelWorkOrderResult(boolean cancelled, WorkOrderView workOrder) {}

    record RedoWorkOrderCommand(String bizNo, String workOrderNo, String remark) {}

    record UpdateServiceAddressCommand(String orderNo, FulfillmentApi.PostalAddressDto shipTo, String buyerEmail) {
        @Override
        public String toString() {
            return "UpdateServiceAddressCommand[orderNo=" + orderNo + "]";
        }
    }

    /**
     * 工单视图。bookable / reschedulable 在履约判定（展示与执行共用 WorkOrderRules），交易的订单动作只读这两个字段。
     *
     * @param status 见 {@link WorkOrderStatus}
     * @param windowStart 时段开始（服务地本地时间）
     * @param onHold 被售后暂停
     * @param bookable 买家现在可预约（待预约、未暂停、签收类已签收）
     * @param reschedulable 买家现在可自助改约（已约、距上门超过 24 小时、未暂停）
     */
    record WorkOrderView(
            String workOrderNo,
            String orderNo,
            long itemId,
            long parentItemId,
            String serviceType,
            String title,
            Quantity quantity,
            String status,
            LocalDate scheduledDate,
            String windowCode,
            LocalTime windowStart,
            LocalTime windowEnd,
            String timeZone,
            String providerName,
            String technicianName,
            String failReason,
            String cancelReason,
            boolean onHold,
            boolean bookable,
            boolean reschedulable,
            String redoOf,
            String combinedWith,
            String deliveryNo,
            Instant completedAt) {}
}
