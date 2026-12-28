package com.yuanyuan.inventory.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;

/**
 * 库存写接口（库存与仓储“服务接口”StockApi）：交易、售后、履约在同一应用内同步调用，与调用方同一本地事务（REQUIRED）。
 * 所有接口以业务单号幂等：重复调用直接返回上次结果。只读汇总 batchGetStock 在 {@link StockQueryApi}。
 *
 * <p>迭代 2 切片 1：选仓走规则链（资格过滤 → 比较规则 → 平台仓优先 → 编码），无仓整单则拆仓（同一卖家最多 maxPackages 个发货仓），
 * 只有一个候选仓时即迭代 1 的单仓行为；运营改派 reallocate 由 StockOrderService 实现。
 */
public interface StockApi {

    /**
     * 提交订单：选仓并预占。幂等键 parentOrderNo（重放返回首次结果）；父单已释放（tombstone）时抛 INV_ORDER_ABORTED。
     * SERVICE 行拒绝（INV_SERVICE_NOT_STOCKED）；主商品任一行不足抛 {@link StockShortageException}（调用方事务整体回滚）；
     * 只缺赠品时不抛异常，锁住主商品并返回 onlyGiftShort = true 与未锁的赠品行。
     */
    SourceAndLockResult sourceAndLock(SourceAndLockCommand cmd);

    /** 只读预演：不锁库存、不记 sourcing_log。结果按 (卖家, 邮编前 3 位, 行) 进程内缓存 5 分钟。 */
    PreviewSourcingResult previewSourcing(PreviewSourcingQuery query);

    /**
     * 使预演缓存失效：清掉该卖家含任一给定 offer 的缓存条目（只清本实例）。交易提交时发现实际预占仓与预演分组不一致（换仓回滚）后调用，
     * 买家立即重新确认时预演按当前库存重算（iteration-4 #295）。不在事务内生效、不回滚。
     */
    default void evictPreview(long sellerId, Set<Long> offerIds) {}

    /**
     * 释放预占（待支付取消、超时关单、下单失败与废单补偿）。幂等键 parentOrderNo（+ orderNos）；只释放 LOCKED 分配。
     * orderNos 为空（整父单）或该父单从未锁定时写 tombstone（保留 7 天），之后同父单号的 sourceAndLock 拒绝。
     */
    void unlock(UnlockCommand cmd);

    /** 按父单号查询锁定状态：NONE / LOCKED / RELEASED / CONFIRMED。 */
    LockStatusView getLockByOrder(String parentOrderNo);

    /** 支付成功确认扣减（locked → committed），幂等键 orderNo；分配已释放（关单后迟到的支付）抛 INV_ALLOCATION_STATE。 */
    void deduct(DeductCommand cmd);

    /** 出库：committed − n，分配全部出库后转 SHIPPED。幂等键 deliveryNo + itemId。 */
    void ship(ShipCommand cmd);

    /**
     * 某发货单（ShipCommand.deliveryNo，履约传包裹号）的出库成本：按 SHIP 流水逐 (订单行, 仓) 返回数量与流水上记下的移动加权单位成本
     * （出库时点的 offer_cost，不事后重算）。履约在出库同一事务内读取并带进 PackageShipped，结算据此确认自营 COGS（一期收尾切片 D，
     * 变更 iteration-4 #400）。没有出库流水返回空；没有成本记录的行 unitCost / cost 为空。只读。
     */
    default List<ShippedCost> shippedCosts(String deliveryNo) {
        return List.of();
    }

    /**
     * 售后回补。分配仍有已扣减未出库数量（未发货仅退款）时释放 committed；否则按退货入仓处理（可售或残次 + n），
     * 目标仓无库存行先建。幂等键 (RESTORE | RESTORE_DEFECTIVE, aftersaleNo, itemId, warehouseId)。
     */
    void restore(RestoreCommand cmd);

    /**
     * 释放子单全部“已扣减未出库”的数量回可售（迭代 4 追加：拒付败诉 / 接受后交易取消未出库子单，不经售后，变更 iteration-4 #130）。
     * 按分配逐条释放 committed（available + n），分配无剩余后转 RELEASED（有出库的转 SHIPPED）；流水 RESTORE、原因 DISPUTE_LOST。
     * 幂等键 (RESTORE, bizNo, itemId, warehouseId)；没有可释放数量时什么也不做。
     *
     * @param bizNo 业务单号（≤ 64），如 拒付号:子单号
     * @return 释放的件数合计
     */
    java.math.BigDecimal releaseUnshipped(String bizNo, String orderNo);

    /** 售后补发：按选仓规则链选仓并扣减（available − n、committed + n，RESHIP_DEDUCT），返回分配供履约建补发发货单。幂等键 aftersaleNo。 */
    List<AllocationView> deductForReship(ReshipDeductCommand cmd);

    /**
     * 运营改派发货仓（迭代 2 切片 1）：释放原仓预占（已扣减的释放 committed），在新仓预占（已扣减则新仓直接扣减），更新分配并记流水，
     * 发 AllocationReallocated（履约据此更新未出库发货单）。原仓已出库的数量不动。幂等键 requestId。
     * 目标仓不足抛 {@link StockShortageException}；分配已全部出库或已释放抛 INV_ALLOCATION_STATE。
     */
    AllocationView reallocate(ReallocateCommand cmd);

    List<AllocationView> getAllocations(String orderNo);

    /** 按待支付订单占用统计（locked 合计），供 report 与风控告警。 */
    List<LockedByUnpaidView> lockedByUnpaid(List<Long> offerIds);

    /** @param regionCode 中国站收货地址 6 位行政区划代码（选仓 NEAREST_PROVINCE，cn-#35），美国站为空 */
    record ShipToDto(String postalCode, String state, String country, String regionCode) {

        public ShipToDto(String postalCode, String state, String country) {
            this(postalCode, state, country, null);
        }
    }

    /**
     * @param itemType GOODS / GIFT（SERVICE 拒绝）
     * @param parentItemId GIFT 行指向主商品行，同仓优先
     * @param lineAmount 行金额（多仓拆仓时按金额选主仓；单仓不使用）
     * @param requiredServiceCoverage 可空
     */
    record LockLine(
            String orderNo,
            long itemId,
            String itemType,
            Long parentItemId,
            long offerId,
            long productId,
            Quantity quantity,
            Money lineAmount,
            Set<String> requiredCapabilities,
            ServiceCoverageDto requiredServiceCoverage) {}

    record ServiceCoverageDto(String zip, String serviceType) {}

    /** @param fixedWarehouseId 只在这个仓分配（到店自提，cn-#144），不够即缺货、不换仓；为空按规则链选仓 */
    record SourceAndLockCommand(
            String parentOrderNo, long sellerId, ShipToDto shipTo, List<LockLine> lines, Long fixedWarehouseId) {

        public SourceAndLockCommand(String parentOrderNo, long sellerId, ShipToDto shipTo, List<LockLine> lines) {
            this(parentOrderNo, sellerId, shipTo, lines, null);
        }
    }

    /**
     * @param type 仓库类型 warehouse.type：SELF_OPERATED / THIRD_PARTY / SELLER_SITE / SUPPLIER（供应商虚拟仓，供应链 S1）；
     *     交易落单按 ShipNodeType.parse(type) 解析业务身份（SUPPLIER → dropship.self.vsmall.2c）。旧构造器为 null
     */
    record WarehouseBrief(
            long id,
            String code,
            String postalCode,
            String state,
            String timezone,
            LocalTime cutoffTime,
            int handlingDays,
            String type) {
        public WarehouseBrief(
                long id,
                String code,
                String postalCode,
                String state,
                String timezone,
                LocalTime cutoffTime,
                int handlingDays) {
            this(id, code, postalCode, state, timezone, cutoffTime, handlingDays, null);
        }
    }

    /** status：LOCKED / DEDUCTED / SHIPPED / RELEASED / REALLOCATED。 */
    record AllocationView(
            String orderNo,
            long itemId,
            String itemType,
            long offerId,
            Quantity quantity,
            WarehouseBrief warehouse,
            String status) {}

    record SourceAndLockResult(
            String parentOrderNo,
            List<AllocationView> allocations,
            boolean split,
            boolean lowStock,
            boolean onlyGiftShort,
            List<ShortageLine> giftShortages) {}

    /** 缺货行：allocatable 为该行可分配到的数量（可售 − 安全库存，扣除同单前序行后）。 */
    record ShortageLine(long itemId, String itemType, long offerId, Quantity requested, BigDecimal allocatable) {}

    /** @param parentOfferId 赠品预演时填主商品 offer，按同仓优先 */
    /** @param requiredServiceType 带送装一体等服务的主商品行：仓库须支持该服务类型到仓提货（迭代 6 切片 6A），可空 */
    record PreviewLine(long offerId, Quantity quantity, Long parentOfferId, String requiredServiceType) {
        public PreviewLine(long offerId, Quantity quantity, Long parentOfferId) {
            this(offerId, quantity, parentOfferId, null);
        }
    }

    /**
     * @param shipToRegionCode 中国站收货地址 6 位行政区划代码（与实际选仓同口径，cn-#35），美国站为空
     * @param fixedWarehouseId 只在这个仓分配（到店自提，cn-#144），与 {@link SourceAndLockCommand} 同口径；为空按规则链选仓
     */
    record PreviewSourcingQuery(
            long sellerId, String shipToZip, List<PreviewLine> lines, String shipToRegionCode, Long fixedWarehouseId) {

        public PreviewSourcingQuery(long sellerId, String shipToZip, List<PreviewLine> lines, String shipToRegionCode) {
            this(sellerId, shipToZip, lines, shipToRegionCode, null);
        }

        public PreviewSourcingQuery(long sellerId, String shipToZip, List<PreviewLine> lines) {
            this(sellerId, shipToZip, lines, null);
        }
    }

    record PreviewAllocation(long offerId, Long warehouseId, boolean deliverable) {}

    record PreviewSourcingResult(
            List<PreviewAllocation> allocations,
            List<WarehouseBrief> warehouses,
            boolean allDeliverable,
            boolean split,
            boolean lowStock) {}

    /** @param orderNos 为空表示整个父单 */
    record UnlockCommand(String parentOrderNo, List<String> orderNos, String reason) {}

    record DeductCommand(String orderNo) {}

    /** @param aborted 已有未过期的 tombstone */
    record LockStatusView(String parentOrderNo, String status, List<AllocationView> allocations, boolean aborted) {}

    record ShipLine(long itemId, long warehouseId, Quantity quantity) {}

    record ShipCommand(String deliveryNo, String orderNo, List<ShipLine> lines) {}

    /**
     * @param unitCost 流水 unit_cost（4 位小数），无成本记录为空
     * @param cost unitCost × quantity 按 Money 规则取 2 位，无成本记录为空
     */
    record ShippedCost(
            long itemId, long offerId, long warehouseId, Quantity quantity, BigDecimal unitCost, Money cost) {}

    /** warehouseId：未发货仅退款为原分配仓；退货为售后单的 return_warehouse_id。 */
    /** @param bizCode 原子单业务身份（售后单上的 biz_code），写入 ReturnRestocked；缺失为空串（平台 SPI A9，platform-spi #71） */
    record RestoreCommand(
            String aftersaleNo,
            String orderNo,
            long itemId,
            long warehouseId,
            Quantity quantity,
            boolean resellable,
            String bizCode) {
        public RestoreCommand {
            bizCode = bizCode == null ? "" : bizCode;
        }
    }

    record ReshipLine(long itemId, long offerId, long productId, Quantity quantity) {}

    record ReshipDeductCommand(
            String aftersaleNo, String orderNo, long sellerId, List<ReshipLine> lines, ShipToDto shipTo) {}

    record LockedByUnpaidView(long offerId, BigDecimal lockedByUnpaid, BigDecimal available) {}

    /** @param quantity 改派数量；为空表示该行在原仓尚未出库的全部数量 */
    record ReallocateCommand(
            String requestId,
            String orderNo,
            long itemId,
            long toWarehouseId,
            Quantity quantity,
            String reason,
            long operatorId,
            String bizCode) {
        /** @param bizCode 该子单业务身份（调用方按订单号取），写入 AllocationReallocated；缺失为空串（平台 SPI A9，platform-spi #71） */
        public ReallocateCommand {
            bizCode = bizCode == null ? "" : bizCode;
        }
    }
}
