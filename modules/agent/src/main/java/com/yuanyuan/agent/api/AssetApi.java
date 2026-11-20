package com.yuanyuan.agent.api;

import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * 公共素材库（平台 SPI 计划 G1，platform-spi #700–#719）：供应链入库、选品上架与引流帖子共用；每张素材记录来源与授权范围。
 *
 * <ul>
 *   <li>登记幂等：同一内容（sha256）或同一外部地址（地址的 SHA-256）只有一行，重复登记返回原行、不改授权；
 *   <li>引用前必须校验（{@link #usable}），引用时登记用途（{@link #bindUsage}，全部可用才登记）；
 *   <li>改授权或撤销（{@link #setLicense}）返回不再覆盖的引用，调用方（G2）据此把未发布的变体置回草稿。
 * </ul>
 *
 * 开关 {@code agent.assets} 关闭时登记照收，{@link #usable} 与 {@link #bindUsage} 一律返回「素材库未启用」不可用。
 *
 * <p>外部图片转存（G1b，platform-spi #733–#735）：以外部地址登记、没有对象 key 的图片登记时入队，worker 任务 {@code agent.asset-rehost}
 * 异步抓取（product {@code ImageIngestApi}，SSRF 防护）并转存到公开前缀 {@code assets/<sha256>.<ext>}，回填 s3Key、sha256、宽高；
 * 不阻塞登记，临时故障退避重试。内容与更早的素材相同时共用同一对象，{@link AssetView#duplicateOf()} 指向更早那一行（各自保留来源与授权）。
 * 开关关闭时队列不消化，打开后补做。
 */
public interface AssetApi {

    /** 来源前缀：{@code SUPPLIER:<供应商 id>}、{@code OWN}、{@code UGC:<评价 id>}、{@code PARTNER}。 */
    String SOURCE_OWN = "OWN";

    String SOURCE_PARTNER = "PARTNER";

    String SOURCE_SUPPLIER_PREFIX = "SUPPLIER:";

    String SOURCE_UGC_PREFIX = "UGC:";

    /** 引用类型（{@link #bindUsage}）。 */
    String REF_POST_VARIANT = "POST_VARIANT";

    String REF_LISTING = "LISTING";

    /** 登记一张素材，返回素材（已有则为原行）。 */
    AssetView register(RegisterAssetCommand cmd);

    AssetView get(long assetId);

    PageResult<AssetView> list(AssetFilter filter);

    /** 这些素材能否用于 usage；不存在的 id 也列为不可用（NOT_FOUND）。 */
    UsableResult usable(List<Long> assetIds, LicenseScope usage);

    /**
     * 校验并登记引用：全部可用时为 (refType, refId) 登记这些素材（同一引用重复登记不重复），有不可用的则什么都不登记、返回原因。
     * 同一引用先前登记、这次不在列表里的素材不动（换图时先 {@link #releaseUsage}）。
     */
    UsableResult bindUsage(String refType, String refId, List<Long> assetIds, LicenseScope usage);

    /** 解除一个引用的全部素材（帖子删除、换图前）。 */
    void releaseUsage(String refType, String refId);

    List<AssetUsageView> usagesOf(long assetId);

    /**
     * 改授权范围、到期时间或撤销（revoked = true 置 REVOKED，false 恢复 ACTIVE）。条件更新（expectedVersion），冲突为 AGT_ASSET_VERSION_CONFLICT。
     *
     * @return 改后的素材与「不再被授权」的引用（撤销时为全部引用）
     */
    LicenseChange setLicense(SetLicenseCommand cmd);

    /**
     * @param type IMAGE / VIDEO
     * @param sourceUrl 外部原图地址（尚未转存时）；与 s3Key 至少一个
     * @param s3Key 自有存储的对象 key
     * @param sha256 内容哈希（已知时，按它去重——也与已转存素材的内容哈希比对；否则按地址去重）
     * @param source 见 SOURCE_*
     * @param sourceRef 来源侧的单据（如货源商品 id），可空
     * @param licenseScopes 为空时按来源取缺省：供应商为 sys_config 供应商缺省（缺省只许站内），OWN 为全部范围，其他为只许站内
     */
    record RegisterAssetCommand(
            String type,
            String sourceUrl,
            String s3Key,
            String sha256,
            Integer width,
            Integer height,
            String source,
            String sourceRef,
            Set<LicenseScope> licenseScopes,
            String licenseNote,
            Instant licenseExpiresAt,
            Long productId,
            long operatorId) {}

    /**
     * @param source 来源精确匹配，或以 {@code :} 结尾时按前缀（如 {@code SUPPLIER:}）
     * @param status ACTIVE / REVOKED
     * @param scope 授权范围含此项
     * @param page 从 1 开始
     */
    record AssetFilter(String source, String status, LicenseScope scope, Long productId, int page, int pageSize) {}

    /**
     * @param status ACTIVE / REVOKED
     * @param rehostStatus 外部图片转存：PENDING / DONE / FAILED；不需要转存（登记时已有对象 key、视频）为空
     * @param duplicateOf 内容 sha256 与更早的素材相同时为那一行的 id（共用同一对象 key），否则为空
     */
    record AssetView(
            long assetId,
            String type,
            String sourceUrl,
            String s3Key,
            String sha256,
            Integer width,
            Integer height,
            String source,
            String sourceRef,
            Set<LicenseScope> licenseScopes,
            String licenseNote,
            Instant licenseExpiresAt,
            Long productId,
            String status,
            int usageCount,
            int version,
            Instant createdAt,
            Instant updatedAt,
            String rehostStatus,
            Long duplicateOf) {}

    /**
     * @param reason NOT_FOUND / NOT_LICENSED（授权范围不含该用途）/ REVOKED / EXPIRED / LIBRARY_DISABLED（开关 agent.assets 关闭）
     * @param messageKey 资源 key（中英文）
     */
    record Unusable(long assetId, String reason, String messageKey) {}

    /** @param allUsable 全部可用（空列表视为可用） */
    record UsableResult(boolean allUsable, List<Long> usable, List<Unusable> unusable) {}

    record AssetUsageView(long assetId, String refType, String refId, LicenseScope usage, Instant createdAt) {}

    record SetLicenseCommand(
            long assetId,
            Set<LicenseScope> licenseScopes,
            String licenseNote,
            Instant licenseExpiresAt,
            boolean revoked,
            int expectedVersion,
            long operatorId) {}

    /** @param affected 不再被授权覆盖的引用（引用登记时的用途不在新范围内，或已撤销） */
    record LicenseChange(AssetView asset, List<AssetUsageView> affected) {}
}
