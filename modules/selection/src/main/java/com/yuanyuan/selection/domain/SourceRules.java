package com.yuanyuan.selection.domain;

import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.trend.ComplianceClass;
import java.time.LocalDate;
import java.util.Optional;

/** 来源调度与配置的规则（纯函数；选品页「合规等级的调度规则」，平台 SPI 计划 X1 步骤 7–8）。 */
public final class SourceRules {

    /** 合同到期前多少天进待办。 */
    public static final int CONTRACT_WARNING_DAYS = 30;

    private SourceRules() {}

    /** 跳过原因；空表示可以调度。 */
    public static Optional<String> skipReason(
            boolean enabled, ComplianceClass compliance, LocalDate contractExpiresAt, LocalDate today) {
        if (!enabled) {
            return Optional.of("DISABLED");
        }
        if (!compliance.schedulable()) {
            return Optional.of("NOT_SCHEDULABLE");
        }
        if (contractExpired(compliance, contractExpiresAt, today)) {
            return Optional.of("CONTRACT_EXPIRED");
        }
        return Optional.empty();
    }

    /** LICENSED_VENDOR：没有到期日或到期日已过（到期日当天仍有效）。 */
    public static boolean contractExpired(ComplianceClass compliance, LocalDate expiresAt, LocalDate today) {
        return compliance == ComplianceClass.LICENSED_VENDOR && (expiresAt == null || expiresAt.isBefore(today));
    }

    /** LICENSED_VENDOR 且 30 天内到期（含已过期但还没被停用的）。 */
    public static boolean contractExpiringSoon(ComplianceClass compliance, LocalDate expiresAt, LocalDate today) {
        return compliance == ComplianceClass.LICENSED_VENDOR
                && expiresAt != null
                && !expiresAt.isAfter(today.plusDays(CONTRACT_WARNING_DAYS));
    }

    /** 失败分类（存 sel_collect_run.error_kind）：契约错误取 {@link SpiException.Kind}，其余为 FAILED。 */
    public static String errorKind(Throwable e) {
        return e instanceof SpiException s ? s.kind().name() : "FAILED";
    }

    /** 给运维看的失败说明（截断到 255，只有类型与消息，消息来自包与平台，已约定不含凭证与个人信息）。 */
    public static String errorDetail(Throwable e) {
        String m = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
        return m.length() > 255 ? m.substring(0, 255) : m;
    }
}
