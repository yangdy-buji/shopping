package com.yuanyuan.inventory.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 管理后台：仓库与选仓规则（由 web-admin 调用，传入 sellerId；库存与仓储“服务接口”WarehouseAdminApi）。
 * 仓库维护、服务区域、服务能力、选仓规则链、模拟与选仓日志为迭代 2 切片 0 契约（default 方法抛 UnsupportedOperationException），
 * 已由切片 1 在 WarehouseAdminService 中全部覆盖（ContractCoverageTest 守护）。
 * 与设计的差异：设计用 JsonNode 表达规则参数与日志明细，api 不引入 Jackson，改为 {@code Map<String, Object>}（变更 #16）。
 */
public interface WarehouseAdminApi {

    List<WarehouseView> listWarehouses(long sellerId);

    /** 新建仓库；幂等键 (sellerId, code)：同编码已存在返回已有 id。新增有仓的州前须先完成该州税务登记（运营流程，不在接口校验）。 */
    default long createWarehouse(SaveWarehouseCommand cmd) {
        throw new UnsupportedOperationException("迭代 2 切片 1 实现");
    }

    /** 修改仓库；按 expectedVersion 条件更新，不一致抛 INV_CONCURRENT_UPDATE。code 不可改。 */
    default void updateWarehouse(long warehouseId, SaveWarehouseCommand cmd, int expectedVersion) {
        throw new UnsupportedOperationException("迭代 2 切片 1 实现");
    }

    /** 改状态（ACTIVE / SUSPENDED / CLOSED）；非 ACTIVE 的仓不参与选仓，已有分配不受影响。默认仓不可停用（INV_WAREHOUSE_DEFAULT_REQUIRED）。 */
    default void changeStatus(long sellerId, long warehouseId, String status, long operatorId) {
        throw new UnsupportedOperationException("迭代 2 切片 1 实现");
    }

    /** 整体替换配送区域（warehouse_service_area）。 */
    default void replaceServiceAreas(long sellerId, long warehouseId, List<ServiceAreaDto> areas, long operatorId) {
        throw new UnsupportedOperationException("迭代 2 切片 1 实现");
    }

    /** 整体替换仓库 × 服务类型的到仓提货能力（warehouse_service_capability；服务类商品启用前可为空）。 */
    default void replaceServiceCapabilities(
            long sellerId, long warehouseId, List<ServiceCapabilityDto> capabilities, long operatorId) {
        throw new UnsupportedOperationException("迭代 2 切片 1 实现");
    }

    /** 仓库 × 服务类型的到仓提货能力（编辑页回显；迭代 2 切片 1 追加，变更 #44）。 */
    default List<ServiceCapabilityDto> listServiceCapabilities(long sellerId, long warehouseId) {
        throw new UnsupportedOperationException("迭代 2 切片 1 实现");
    }

    /** 选仓规则链（sourcing_rule_config）与设置（sourcing_setting），未配置时返回默认顺序。 */
    /** 仓到省份时效（中国站 NEAREST_PROVINCE，cn-#35；后台页 C4-2d2），按省份代码排序。 */
    default List<ProvinceTransitDto> listProvinceTransit(long sellerId, long warehouseId) {
        throw new UnsupportedOperationException("not implemented");
    }

    /** 整体替换一个仓的省份时效；省份为区划代码前两位，天数 1–30，省份不重复。 */
    default void replaceProvinceTransit(
            long sellerId, long warehouseId, List<ProvinceTransitDto> rows, long operatorId) {
        throw new UnsupportedOperationException("not implemented");
    }

    default RuleChainView getRuleChain(long sellerId) {
        throw new UnsupportedOperationException("迭代 2 切片 1 实现");
    }

    /** 保存规则链（乐观锁 expectedVersion；前端发布前二次确认）。 */
    default void saveRuleChain(SaveRuleChainCommand cmd) {
        throw new UnsupportedOperationException("迭代 2 切片 1 实现");
    }

    /** 单笔模拟（shipToZip + lines），或用过去 historyDays 天订单批量模拟；可带 rulesOverride 试算未发布的规则。只读。 */
    default SimulationResult simulate(SimulateCommand cmd) {
        throw new UnsupportedOperationException("迭代 2 切片 1 实现");
    }

    /** 选仓日志（“为什么这单从这个仓发”）。 */
    default PageResult<SourcingLogView> sourcingLogs(SourcingLogQuery query) {
        throw new UnsupportedOperationException("迭代 2 切片 1 实现");
    }

    /** @param areaType STATE / ZIP3 / ZIP5；excluded = true 为排除区域 */
    record ServiceAreaDto(String areaType, String areaCode, boolean excluded) {}

    record ProvinceTransitDto(String provinceCode, int transitDays) {}

    /**
     * 仓库地址。美国：state 两位州代码、postalCode 5 位邮编；中国（cn-#47，与发货地址 cn-#34 同一约定）：state 省份名、city 城市名、
     * district 区县名、regionCode 区县级 6 位行政区划代码，postalCode 选填。
     */
    record AddressDto(
            String line1,
            String line2,
            String city,
            String state,
            String postalCode,
            String country,
            String district,
            String regionCode) {

        /** 美国地址的形状（中国站之前的 6 参）：区县与区划代码为空。 */
        public AddressDto(String line1, String line2, String city, String state, String postalCode, String country) {
            this(line1, line2, city, state, postalCode, country, null, null);
        }
    }

    /** @param isDefault 该卖家该 operatorType 的默认仓（选仓只有一个候选时直接返回） */
    record WarehouseView(
            long id,
            String code,
            String name,
            String type,
            String operatorType,
            AddressDto address,
            String timezone,
            LocalTime cutoffTime,
            int handlingDays,
            Set<String> capabilities,
            List<ServiceAreaDto> serviceAreas,
            int priority,
            boolean isDefault,
            String status,
            int version) {}

    /** @param zipPrefixes 服务方覆盖的收货邮编前缀 */
    record ServiceCapabilityDto(String serviceType, long providerId, List<String> zipPrefixes, boolean enabled) {}

    /**
     * 设计的 SaveWarehouseCommand 没有 operatorType / isDefault，WarehouseView 有，这里补上（变更 #16）。
     *
     * @param type SELF_OPERATED / THIRD_PARTY / SELLER_SITE / SUPPLIER（供应商虚拟仓，供应链 S1：开关 inventory.supplier-warehouse 打开才能建，
     *     运营方须为 PLATFORM、不能设为默认仓、类型建后不能改为或改出 SUPPLIER；优先级缺省 {@link #SUPPLIER_DEFAULT_PRIORITY}）
     * @param operatorType PLATFORM（平台配送仓）/ SELLER（商家声明库存仓）
     * @param capabilities 仓库能力，如 HAZMAT、FOOD
     */
    /** 供应商虚拟仓的缺省优先级（越小越优先；普通仓缺省 100）：选仓规则链平手时排在自营仓之后。由接口层在请求未带优先级时取用。 */
    int SUPPLIER_DEFAULT_PRIORITY = 500;

    record SaveWarehouseCommand(
            long sellerId,
            String code,
            String name,
            String type,
            String operatorType,
            AddressDto address,
            String timezone,
            LocalTime cutoffTime,
            int handlingDays,
            Set<String> capabilities,
            int priority,
            boolean isDefault,
            long operatorId) {}

    /**
     * @param ruleCode WHOLE_ORDER / NEAREST_ZONE / CUTOFF / COVERAGE_DAYS / WAREHOUSE_PRIORITY
     * @param params 规则参数（设计为 JsonNode）
     */
    record SourcingRuleView(String ruleCode, int sortOrder, boolean enabled, Map<String, Object> params) {}

    /**
     * 设计 getRuleChain 只返回规则列表，maxPackages 等设置与 version 无处读取，这里合并为一个视图（变更 #16）。
     *
     * @param maxPackages 同一卖家最多发货仓数（默认 3）
     */
    record RuleChainView(
            long sellerId,
            List<SourcingRuleView> rules,
            int maxPackages,
            boolean allowSafetyStockFallback,
            int version) {}

    record SaveRuleChainCommand(
            long sellerId,
            List<SourcingRuleView> rules,
            int maxPackages,
            boolean allowSafetyStockFallback,
            int expectedVersion,
            long operatorId) {}

    /** @param historyDays 非空则用历史订单批量模拟（此时 shipToZip / lines 忽略） */
    record SimulateCommand(
            long sellerId,
            String shipToZip,
            List<StockApi.PreviewLine> lines,
            Integer historyDays,
            List<SourcingRuleView> rulesOverride) {}

    record RuleDecisionView(String ruleCode, List<Long> keptWarehouseIds, String reason) {}

    /** splitRate、avgZone 只在批量模拟时有值。 */
    record SimulationResult(
            List<RuleDecisionView> trace,
            List<StockApi.PreviewAllocation> allocations,
            BigDecimal splitRate,
            BigDecimal avgZone,
            int sampleSize) {}

    record SourcingLogQuery(long sellerId, String bizNo, Instant from, Instant to, PageQuery page) {}

    /** candidates / excluded / ruleTrace / result 为 sourcing_log 的 JSON 明细（设计为 JsonNode）。 */
    record SourcingLogView(
            String bizNo,
            String shipToZip,
            List<Map<String, Object>> candidates,
            List<Map<String, Object>> excluded,
            List<RuleDecisionView> ruleTrace,
            Map<String, Object> result,
            boolean split,
            boolean fallbackUsed,
            Instant createdAt) {}
}
