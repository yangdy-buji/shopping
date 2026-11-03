package com.yuanyuan.fulfillment.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.DeliveryBy;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 商家工作台履约配置（履约“服务接口（Java）”SellerFulfillmentApi；由 web-admin 调用并传入 sellerId，一期自营 seller_id = 1）。
 * 迭代 2 只提供运费模板（管理后台“运费模板”页）；迭代 3 追加发货中心（打单队列、批量打单、合并面单、作废、扫码出库、交接单）、商家配送
 * （录入运单号发货、批量导入、改运单号）、FTC 延迟登记、改地址风控复核与发货设置（default 方法，实现随切片 1；变更 #15）。
 * 服务券核销台与凭证池随虚拟商品加入（变更 iteration-3 #35）。
 * listing（发品助手）只读调用 listFreightTemplates。
 */
public interface SellerFulfillmentApi {

    /** 新建（id 为空）或修改；isDefault = true 时取消同卖家其他默认模板；修改按 expectedVersion 条件更新。返回模板 id。 */
    long saveFreightTemplate(FreightTemplateDto template);

    List<FreightTemplateDto> listFreightTemplates(long sellerId);

    /** 停用（status = DISABLED）；仍被 offer 引用的模板也可停用，计价改用卖家默认模板（设计未定义，变更 #15）。 */
    void disableFreightTemplate(long sellerId, long templateId, long operatorId);

    /**
     * @param regionType ALL / STATE
     * @param regionCodes STATE 时的州代码，如 ["AK","HI"]
     * @param undeliverable true = 不配送该区域
     * @param firstUnit 首重（oz）或首件，按模板 chargeMode
     */
    record FreightRuleDto(
            String serviceLevel,
            String regionType,
            List<String> regionCodes,
            boolean undeliverable,
            BigDecimal firstUnit,
            Money firstFee,
            BigDecimal additionalUnit,
            Money additionalFee,
            int priority) {}

    /**
     * @param chargeMode FIXED / BY_WEIGHT / BY_QUANTITY
     * @param status ACTIVE / DISABLED（保存时忽略）
     * @param version 修改时为 expectedVersion
     * @param deliveryBy PLATFORM（平台配送运费模板）/ SELLER（商家配送运费模板）；为空按 PLATFORM（切片 1 追加，变更 #15 决定）
     */
    record FreightTemplateDto(
            Long id,
            long sellerId,
            String name,
            String chargeMode,
            boolean isDefault,
            List<FreightRuleDto> rules,
            String status,
            Integer version,
            Long operatorId,
            DeliveryBy deliveryBy) {

        /** 追加 deliveryBy 前的构造器（保持源码兼容），配送方按 PLATFORM。 */
        public FreightTemplateDto(
                Long id,
                long sellerId,
                String name,
                String chargeMode,
                boolean isDefault,
                List<FreightRuleDto> rules,
                String status,
                Integer version,
                Long operatorId) {
            this(id, sellerId, name, chargeMode, isDefault, rules, status, version, operatorId, DeliveryBy.PLATFORM);
        }
    }

    // ---------------- 迭代 3 追加：发货中心（管理后台 #32）与发货设置（#8） ----------------

    private static UnsupportedOperationException notYet() {
        return new UnsupportedOperationException("iteration 3 contract, not implemented yet");
    }

    /**
     * 发货单列表。tab：平台配送 PENDING_LABEL（待打单）/ LABEL_FAILED（打单异常）/ LABELED（已打单待出库）/ TO_HANDOVER（已出库待交接）/ SHIPPED；
     * 商家配送 TO_SHIP / OVERDUE / SHIPPED_NO_PICKUP / SHIPPED；另有 RISK_HOLD（改地址待复核）、RESHIP（补发单）。
     */
    default PageResult<DeliveryOrderRowView> listDeliveryOrders(DeliveryOrderQuery query) {
        throw notYet();
    }

    /** 人工批量打单（自动条件不满足的兜底队列）；逐单返回结果，失败的留在异常队列。幂等键：发货单号 + 包裹序号。 */
    default BatchLabelResult batchCreateLabels(BatchLabelCommand cmd) {
        throw notYet();
    }

    /** 合并打印面单与拣货单（含作业指引），返回打印批次号（管理后台据此生成短时下载地址，变更 #45）；重打同样走这里。 */
    default String mergeLabelsPdf(long sellerId, List<String> packageNos) {
        throw notYet();
    }

    /**
     * 下载合并打印的面单 PDF（切片 1 追加，变更 iteration-3 #45）：mergeLabelsPdf 返回批次号，管理后台经鉴权接口按批次号下载；
     * 面单含收件地址，不放公开对象存储，24 小时后清理。过期或不属于该卖家抛 FUL_PACKAGE_NOT_FOUND。
     */
    default byte[] downloadLabelBatch(long sellerId, String batchNo) {
        throw notYet();
    }

    /** 作废面单（出库前，未挂交接批次）；已挂交接批次抛 FUL_ALREADY_HANDED_OVER。发货单回到 PENDING_LABEL。 */
    default void voidLabel(long sellerId, String packageNo, long operatorId) {
        throw notYet();
    }

    /**
     * 扫码出库（兼容键盘楔式扫码枪）：包裹 → OUTBOUND，同步调库存 ship（committed 归零），发 PackageShipped；发货单全部发出时满足条件发 OrderShipped。
     * 返回出库结果供扫描页展示（设计返回 void，变更 #15）。幂等键 trackingNo（重复扫描返回同一结果）。
     */
    default OutboundResult confirmOutbound(ScanOutboundCommand cmd) {
        throw notYet();
    }

    /** 商家配送：录入运单号点击发货；校验格式与全局唯一、无售后暂停与拦截、订单未关闭、addressVersion 一致。幂等键 deliveryNo + trackingNo。 */
    default ShipResult shipBySeller(ShipCommand cmd) {
        throw notYet();
    }

    /** CSV 批量导入运单号（列：deliveryNo, carrierCode, trackingNo, itemId, quantity），逐行返回结果；幂等键 fileRef。 */
    default BatchShipResult importTracking(ImportTrackingCommand cmd) {
        throw notYet();
    }

    /** 揽收前、发货后 24 小时内可改一次运单号，否则 FUL_TRACKING_UPDATE_DENIED。 */
    default void updateTrackingNo(UpdateTrackingCommand cmd) {
        throw notYet();
    }

    /** 发货弹窗的承运商字典。 */
    default List<CarrierOptionView> listSellerCarriers() {
        throw notYet();
    }

    /** 生成当日交接单（USPS ScanForm / UPS 揽收预约）；幂等键 (warehouseId, carrierCode, date)；无待交接包裹抛 FUL_HANDOVER_EMPTY。 */
    default HandoverView createHandover(CreateHandoverCommand cmd) {
        throw notYet();
    }

    /** 交接单列表（按仓与业务日，America/Los_Angeles）。 */
    default List<HandoverView> listHandovers(long sellerId, Long warehouseId, LocalDate date) {
        throw notYet();
    }

    /**
     * FTC 延迟：仓库或采购登记新的预计发货日（平台配送；商家配送在发货页填写）；未登记时按 sys_config 默认顺延。
     * 只能在当前发货期限前登记；重复登记以最后一次为准（通知在 current_ship_by 当天发出）。
     */
    default void registerNewShipBy(RegisterShipByCommand cmd) {
        throw notYet();
    }

    /** 管理后台订单详情：FTC 延迟通知记录与买家回复。 */
    default List<BuyerFulfillmentApi.DelayNoticeView> listDelayNotices(long sellerId, String orderNo) {
        throw notYet();
    }

    /** 改地址命中人工复核的发货单审核通过后解除风控暂停（写审计由 web-admin 同事务调用 AuditApi）。 */
    default void releaseRiskHold(long sellerId, String deliveryNo, long operatorId) {
        throw notYet();
    }

    default void saveShippingRules(long sellerId, List<ShippingRuleDto> rules, int expectedVersion, long operatorId) {
        throw notYet();
    }

    default ShippingRulesView listShippingRules(long sellerId) {
        throw notYet();
    }

    default void savePackagingPresets(long sellerId, List<PackagingPresetDto> presets, long operatorId) {
        throw notYet();
    }

    default List<PackagingPresetDto> listPackagingPresets(long sellerId) {
        throw notYet();
    }

    /** 自动打单开关、冷静期、打单模式、发货时点、揽收前展示运单号；按 expectedVersion 条件更新。 */
    default void saveSetting(FulfillmentSettingDto setting) {
        throw notYet();
    }

    default FulfillmentSettingDto getSetting(long sellerId) {
        throw notYet();
    }

    /** @param tab 见 listDeliveryOrders */
    record DeliveryOrderQuery(
            long sellerId, String tab, Long warehouseId, String carrierCode, String keyword, PageQuery page) {}

    /**
     * @param shipToCityState 只到城市与州（不含街道与姓名）
     * @param addressChanged 买家改过地址（商家配送待发货列表标“地址已变更”）
     */
    record DeliveryOrderRowView(
            String deliveryNo,
            String orderNo,
            DeliveryBy deliveryBy,
            String deliveryType,
            String itemsSummary,
            String shipToCityState,
            DeliveryStatus status,
            LabelFailReason labelFailReason,
            String serviceLevel,
            String trackingNo,
            boolean signatureRequired,
            boolean insured,
            boolean addressChanged,
            int addressVersion,
            Instant autoLabelAt,
            Instant promisedShipBy,
            Instant currentShipBy) {}

    record PackageLine(long itemId, Quantity quantity) {}

    /** 人工打单时覆盖估算：包裹拆分、箱规与实际称重。 */
    record PackageInput(
            String deliveryNo, int seq, List<PackageLine> items, String packagingCode, BigDecimal weightOz) {}

    record BatchLabelCommand(long sellerId, List<String> deliveryNos, List<PackageInput> overrides, long operatorId) {}

    record LabelOutcome(
            String deliveryNo, boolean success, String packageNo, String trackingNo, LabelFailReason failReason) {}

    record BatchLabelResult(List<LabelOutcome> outcomes) {}

    record ScanOutboundCommand(long sellerId, String trackingNo, long operatorId) {}

    /** @param allShipped 子单全部发货单已终结且至少一张发出（已发 OrderShipped） */
    record OutboundResult(
            String packageNo, String deliveryNo, String orderNo, DeliveryStatus deliveryStatus, boolean allShipped) {}

    /** @param addressVersion 发货弹窗展示的地址版本，与当前不一致抛 FUL_ADDRESS_CHANGED */
    record ShipCommand(
            long sellerId,
            String deliveryNo,
            int addressVersion,
            List<ShipPackageInput> packages,
            LocalDate newShipBy,
            long operatorId) {}

    /** @param carrierNameOther / trackingUrl 承运商为 OTHER 时必填 */
    record ShipPackageInput(
            String carrierCode,
            String carrierNameOther,
            String trackingUrl,
            String trackingNo,
            List<PackageLine> items) {}

    record ShipResult(String deliveryNo, DeliveryStatus status, List<String> packageNos, boolean allShipped) {}

    record ImportTrackingCommand(long sellerId, String fileRef, long operatorId) {}

    /** @param code FORMAT_INVALID / TRACKING_REUSED / HOLD / CLOSED / ADDRESS_CHANGED */
    record ShipRowError(int rowNo, String deliveryNo, String code) {}

    record BatchShipResult(int succeeded, int failed, List<ShipRowError> errors) {}

    record UpdateTrackingCommand(
            long sellerId, String packageNo, String carrierCode, String trackingNo, long operatorId) {}

    record CarrierOptionView(String carrierCode, String name, String trackingRegex, boolean requireNameAndUrl) {}

    record CreateHandoverCommand(
            long sellerId, long warehouseId, String carrierCode, LocalDate date, long operatorId) {}

    record HandoverView(
            String batchNo,
            long warehouseId,
            String carrierCode,
            LocalDate date,
            int packageCount,
            String documentUrl) {}

    /** @param newShipBy 为空表示无法给出日期（必须买家明确同意） */
    record RegisterShipByCommand(
            long sellerId, String deliveryNo, LocalDate newShipBy, String reason, long operatorId) {}

    /**
     * @param direction OUTBOUND / RETURN
     * @param strategy FIXED / CHEAPEST
     */
    record ShippingRuleDto(
            String direction,
            int priority,
            BigDecimal weightMinOz,
            BigDecimal weightMaxOz,
            List<String> candidateServices,
            String strategy,
            Integer maxTransitDays,
            boolean enabled,
            List<String> addressTypes,
            List<String> hazmatClasses,
            BigDecimal maxLengthIn,
            BigDecimal maxGirthIn) {}

    record ShippingRulesView(List<ShippingRuleDto> rules, int version) {}

    record PackagingPresetDto(
            String code,
            String name,
            BigDecimal lengthIn,
            BigDecimal widthIn,
            BigDecimal heightIn,
            BigDecimal tareWeightOz,
            BigDecimal maxWeightOz,
            boolean enabled) {}

    /**
     * @param labelMode PER_ORDER（冷静期后逐单）/ BATCH_AT_CUTOFF（按揽收截单批量）
     * @param shipTrigger SCAN / FIRST_PICKUP / EITHER
     * @param expectedVersion 读取时为当前版本
     */
    record FulfillmentSettingDto(
            long sellerId,
            boolean autoLabelEnabled,
            int coolingMinutes,
            String labelMode,
            String shipTrigger,
            boolean showTrackingBeforePickup,
            int expectedVersion,
            Long operatorId) {}
}
