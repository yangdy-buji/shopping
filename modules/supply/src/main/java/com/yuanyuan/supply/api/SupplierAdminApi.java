package com.yuanyuan.supply.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 供应商、连接与承运商映射的增改查（管理后台 S8 经 web-admin 调用；审计由调用方记）。全部按业务键幂等：同编码的供应商、同连接 id 的连接重复创建报冲突。
 *
 * <p>连接：{@code connectionId} 是运行时连接登记 {@code shop.biz.connections} 的键（凭证与连接参数在部署配置里，表只存展示用的引用名；
 * platform-spi #321）。创建时校验该连接存在且属于供应商的提供方，并对提供方跑 {@code SupplyProfileValidator}。
 */
public interface SupplierAdminApi {

    String STATUS_ACTIVE = "ACTIVE";
    String STATUS_SUSPENDED = "SUSPENDED";
    String STATUS_DISABLED = "DISABLED";

    long createSupplier(SaveSupplierCommand cmd);

    /** 按 expectedVersion 条件更新；编码与提供方不可改。 */
    void updateSupplier(long supplierId, SaveSupplierCommand cmd, int expectedVersion);

    /** ACTIVE / SUSPENDED：停用的供应商不参与路由。 */
    void changeSupplierStatus(long supplierId, String status, long operatorId);

    SupplierView getSupplier(long supplierId);

    List<SupplierView> listSuppliers();

    long createConnection(SaveConnectionCommand cmd);

    /** ACTIVE / DISABLED。 */
    void changeConnectionStatus(long connectionRowId, String status, long operatorId);

    /**
     * 修改连接的展示信息（凭证与 Webhook 密钥的引用名、展示参数、限流与日预算）；连接 id 与环境不可改（取自部署配置）。按 expectedVersion
     * 条件更新，版本不符 {@code SUP_CONCURRENT_UPDATE}（S8，platform-spi #391）。
     */
    void updateConnection(long connectionRowId, UpdateConnectionCommand cmd, int expectedVersion);

    /**
     * 部署配置 {@code shop.biz.connections} 里属于该供应商提供方、还没有被任何供应商登记的连接 id（后台新建连接的下拉；一个连接 id
     * 只能给一个供应商，platform-spi #360、#391）。
     */
    List<String> availableConnectionIds(long supplierId);

    List<ConnectionView> listConnections(long supplierId);

    /** 按（供应商, 规范化名称）新增或修改；名称规范化为去首尾空白、小写。返回映射 id。 */
    long saveCarrierMapping(SaveCarrierMappingCommand cmd);

    List<CarrierMappingView> listCarrierMappings(long supplierId);

    /**
     * @param fulfillmentModes DROPSHIP_TO_CONSUMER / SHIP_TO_WAREHOUSE
     * @param paymentMode PREPAID_WALLET / PAY_PER_ORDER / CREDIT_TERMS / OFFLINE
     * @param warehouseId 供应商虚拟仓（库存 type = SUPPLIER），可空
     */
    record SaveSupplierCommand(
            String code,
            String name,
            String providerCode,
            Set<String> fulfillmentModes,
            String paymentMode,
            String defaultShipFrom,
            Long warehouseId,
            int slaDays,
            Long returnAddressId,
            long operatorId) {}

    record SupplierView(
            long supplierId,
            String code,
            String name,
            String providerCode,
            Set<String> fulfillmentModes,
            String paymentMode,
            String defaultShipFrom,
            Long warehouseId,
            int slaDays,
            Long returnAddressId,
            String status,
            int version,
            Instant updatedAt) {}

    /**
     * @param connectionId 运行时连接 id
     * @param credentialRef / webhookSecretRef 展示用的引用名（Secrets Manager 名），不接收明文
     * @param settings 不含密钥的展示参数
     */
    record SaveConnectionCommand(
            long supplierId,
            String connectionId,
            String credentialRef,
            String webhookSecretRef,
            Map<String, String> settings,
            Integer qpsLimit,
            Integer dailyBudget,
            long operatorId) {}

    /**
     * @param healthStatus UNKNOWN / UP / ERROR（鉴权失败）/ FROZEN（账号被封）
     */
    record ConnectionView(
            long id,
            long supplierId,
            String connectionId,
            String providerCode,
            String environment,
            String credentialRef,
            String webhookSecretRef,
            Map<String, String> settings,
            Integer qpsLimit,
            Integer dailyBudget,
            String status,
            String healthStatus,
            Instant lastHealthAt,
            String lastError,
            Instant lastErrorAt,
            int version) {}

    /** @param credentialRef / webhookSecretRef 引用名（Secrets Manager 名），不接收明文；空 = 清除 */
    record UpdateConnectionCommand(
            String credentialRef,
            String webhookSecretRef,
            Map<String, String> settings,
            Integer qpsLimit,
            Integer dailyBudget,
            long operatorId) {}

    record SaveCarrierMappingCommand(
            long supplierId, String extCarrierName, String carrierCode, boolean active, long operatorId) {}

    record CarrierMappingView(long id, long supplierId, String extCarrierName, String carrierCode, boolean active) {}
}
