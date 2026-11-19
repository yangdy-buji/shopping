package com.yuanyuan.selection.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 热度来源的后台配置（平台 SPI 计划 X1 步骤 8；选品页「注册与契约测试」：后台“热度来源”页自动列出已装配的提供方及其声明）。
 *
 * <ul>
 *   <li>来源 = 已装配的提供方：selection 的三个平台默认提供方（internal、manual、websearch）+ 运行时加载的接入包里的热度来源（如 youtube）。
 *       第一次列出时补一行缺省配置（未启用、权重 1.0）。
 *   <li>启用时须确认合规等级；{@code LICENSED_VENDOR} 另须合同编号与未过期的到期日（到期前 30 天进工作台待办，到期由采集任务自动停用）。
 *   <li>写操作要求总开关 {@code selection.enabled} 打开（关闭时后台只读，{@code SEL_DISABLED}）；条件更新（version），冲突 {@code SEL_SOURCE_VERSION_CONFLICT}。
 * </ul>
 */
public interface TrendSourceAdminApi {

    /** 全部来源（平台默认在前，按 code）与最近一次采集结果。 */
    List<SourceView> listSources();

    /** 改启停、权重、来源参数与合同信息。 */
    SourceView updateSource(UpdateSourceCommand command);

    /** 最近的采集记录（按业务日倒序、来源）。 */
    List<CollectRunView> recentRuns(int limit);

    /** 最近入库的信号（可按来源过滤，空串为全部；最多 200 条）。 */
    List<SignalView> recentSignals(String sourceCode, int limit);

    /** 总开关是否打开（后台据此显示只读）。 */
    boolean enabled();

    /**
     * @param code 来源 code
     * @param name 显示名（提供方描述）
     * @param platformDefault 平台默认提供方（selection 内置），否则是接入包
     * @param installed 当前已装配（接入包被停用或加载失败时为 false，配置保留）
     * @param capabilities 声明的能力
     * @param metricTypes 声明的原始值口径
     * @param compliance 合规等级
     * @param schedulable 当前能否被定时任务调度（启用、合规允许、合同未过期）
     * @param dataRetentionDays 条款要求的最长保留天数
     * @param attributionRequired 展示须标注来源
     * @param settings 来源参数（不含凭证）
     * @param contractExpiringSoon 合同 30 天内到期
     */
    record SourceView(
            String code,
            String name,
            boolean platformDefault,
            boolean installed,
            boolean enabled,
            List<String> capabilities,
            List<String> metricTypes,
            String compliance,
            boolean schedulable,
            long dataRetentionDays,
            boolean attributionRequired,
            BigDecimal weight,
            Map<String, String> settings,
            String contractNo,
            LocalDate contractExpiresAt,
            boolean contractExpiringSoon,
            Long complianceConfirmedBy,
            Instant complianceConfirmedAt,
            Instant lastRunAt,
            String lastStatus,
            String lastError,
            int version) {}

    /**
     * @param complianceConfirmed 启用时须为 true（确认合规等级）
     * @param settings 为 null 时不改
     * @param contractNo 只对 LICENSED_VENDOR 有意义
     */
    record UpdateSourceCommand(
            String code,
            int version,
            boolean enabled,
            boolean complianceConfirmed,
            BigDecimal weight,
            Map<String, String> settings,
            String contractNo,
            LocalDate contractExpiresAt,
            long operatorId) {}

    /**
     * @param phase DISCOVER / VERIFY
     * @param status SUCCEEDED / FAILED / SKIPPED
     * @param errorKind 失败分类（SpiException.Kind 名称，或 FLAG_OFF、CONTRACT_EXPIRED、NO_KEYWORDS 等跳过原因）
     */
    record CollectRunView(
            LocalDate bizDate,
            String sourceCode,
            String phase,
            String status,
            int signalCount,
            String errorKind,
            int attempts,
            Instant startedAt,
            Instant finishedAt) {}

    record SignalView(
            long id,
            String sourceCode,
            LocalDate bizDate,
            String kind,
            String subject,
            String metricType,
            BigDecimal rawValue,
            List<String> evidenceUrls,
            Instant observedAt) {}
}
