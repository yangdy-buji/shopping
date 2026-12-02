package com.yuanyuan.web.admin.supply;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.supply.api.SupplyError;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 供应链后台控制器共用的写操作外壳与入参转换（平台 SPI 计划 S4 的 SupplyAdminController 拆分到 S8 的各控制器时抽出，platform-spi #390）。
 *
 * <p>写操作：Idempotency-Key 重放 + 成功后写审计。业务在供应链自己的事务里提交（部分操作还要在事务外调用接入包），所以审计在其后单独记录
 * （同 #358；审计动作 {@code supply:*} 归入 7 年保留）。
 */
@Component
class SupplyAdminSupport {

    private static final Pattern AMOUNT = Pattern.compile("^\\d{1,16}(\\.\\d{1,2})?$");

    private final AuditApi audit;
    private final AdminIdempotency idempotency;

    SupplyAdminSupport(AuditApi audit, AdminIdempotency idempotency) {
        this.audit = audit;
        this.idempotency = idempotency;
    }

    /**
     * @param target 从结果取审计对象 id
     * @param detail 审计明细（不含个人信息、不含密钥），可空
     */
    <T> T write(
            HttpServletRequest http,
            SessionPrincipal p,
            String action,
            String targetType,
            String idempotencyKey,
            Object body,
            Class<T> type,
            Function<T, String> target,
            Map<String, Object> detail,
            Supplier<T> call) {
        return idempotency.run("admin:" + p.accountId(), "supply.admin." + action, idempotencyKey, body, type, () -> {
            T result = call.get();
            record(http, p, action, targetType, target.apply(result), detail);
            return result;
        });
    }

    void record(
            HttpServletRequest http,
            SessionPrincipal p,
            String action,
            String targetType,
            String targetId,
            Map<String, Object> detail) {
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                p.accountId(),
                1L,
                action,
                targetType,
                targetId == null ? "" : targetId,
                detail == null ? Map.of() : detail,
                null,
                http.getRemoteAddr()));
    }

    static Money money(String amount) {
        if (amount == null || amount.isBlank()) {
            return null;
        }
        if (!AMOUNT.matcher(amount.trim()).matches()) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        return Money.of(new BigDecimal(amount.trim()), SiteContext.currency());
    }

    static BigDecimal decimal(String s) {
        try {
            return new BigDecimal(s.trim());
        } catch (NumberFormatException e) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
    }

    static long id(String s) {
        try {
            return Long.parseLong(s == null ? "" : s.trim());
        } catch (NumberFormatException e) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
    }

    static Long optionalId(String s) {
        return s == null || s.isBlank() ? null : id(s);
    }

    static String str(Long v) {
        return v == null ? null : String.valueOf(v);
    }

    static int limit(int requested, int max) {
        return Math.max(1, Math.min(requested, max));
    }
}
