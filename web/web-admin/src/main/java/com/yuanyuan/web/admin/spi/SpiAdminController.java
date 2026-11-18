package com.yuanyuan.web.admin.spi;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.config.api.BizIdentityApi;
import com.yuanyuan.config.api.BizIdentityView;
import com.yuanyuan.config.api.ConfigError;
import com.yuanyuan.config.api.SpiPackageStateApi;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.spi.runtime.EffectiveConfig;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.ext.PlatformDefaultPackage;
import com.yuanyuan.spi.runtime.observe.RecentCalls;
import com.yuanyuan.spi.runtime.plugin.PackageStatus;
import com.yuanyuan.spi.runtime.plugin.SpiPackageStates;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台「平台配置 → 扩展与接入」（平台 SPI 计划 R6，变更 platform-spi #270–#279）。
 *
 * <ul>
 *   <li>包列表：编码、类型、版本、状态、最近错误、本实例近一小时调用量与失败率（spi:read）；
 *   <li>启停包（spi:manage）：写 sys_config 停用清单与审计在同一事务，提交后本实例立即对齐，其他实例最迟一个对齐间隔（15 秒），
 *       重启后保持；关键包停用要在请求里带上包编码二次确认。停用后调用改走父身份的绑定或默认实现；
 *   <li>业务身份树与每个身份合并后的配置（只读，逐项标出取自哪个身份；配置随部署文件下发，不在线编辑）（spi:read）；
 *   <li>业务身份的新增、停用与启用（biz-identity:manage）：停用的身份不能再产生新订单。
 * </ul>
 * 只经 {@link SpiInvoker} 查看包与配置、经 {@link SpiPackageStates} 让本实例对齐（平台 SPI 计划 R5：不引用包命名空间里的类）。
 */
@Tag(name = "admin-spi")
@RestController
@RequestMapping("/api/admin/v1/spi")
class SpiAdminController {

    /** 平台默认包在列表里的类型。 */
    static final String PLATFORM_TYPE = "platform";

    static final String ACTION_PACKAGE_DISABLE = "spi:package:disable";
    static final String ACTION_PACKAGE_ENABLE = "spi:package:enable";
    static final String ACTION_IDENTITY_CREATE = "biz-identity:create";
    static final String ACTION_IDENTITY_DISABLE = "biz-identity:disable";
    static final String ACTION_IDENTITY_ENABLE = "biz-identity:enable";

    private final SpiInvoker spi;
    private final SpiPackageStates states;
    private final SpiPackageStateApi stateStore;
    private final BizIdentityApi identities;
    private final AuditApi audit;
    private final TransactionTemplate tx;
    private final ObjectProvider<PlatformDefaultPackage> platformPackage;

    SpiAdminController(
            ObjectProvider<PlatformDefaultPackage> platformPackage,
            SpiInvoker spi,
            SpiPackageStates states,
            SpiPackageStateApi stateStore,
            BizIdentityApi identities,
            AuditApi audit,
            TransactionTemplate tx) {
        this.platformPackage = platformPackage;
        this.spi = spi;
        this.states = states;
        this.stateStore = stateStore;
        this.identities = identities;
        this.audit = audit;
        this.tx = tx;
    }

    /**
     * @param type 包类型（connector / business / scene；平台默认包为 platform）
     * @param state 本实例上的状态 ACTIVE / DISABLED / FAILED
     * @param disabledInConfig 停用清单里有它（与 state 不一致说明本实例尚未对齐）
     * @param providers 包里的提供方（实现类简名:code）
     * @param error 最近错误：加载或重新启用失败的原因
     * @param calls1h 本实例近一小时调用量
     * @param failures1h 本实例近一小时失败数（不含业务拒绝）
     * @param failureRate1h 失败率 0–1
     * @param lastFailureAt 本实例最近一次调用失败的时间
     * @param lastFailure 最近一次调用失败：契约或扩展点 · 结果分类
     */
    record SpiPackageItem(
            String code,
            String version,
            String type,
            boolean critical,
            String state,
            boolean disabledInConfig,
            String source,
            List<String> providers,
            String error,
            Instant updatedAt,
            long calls1h,
            long failures1h,
            double failureRate1h,
            Instant lastFailureAt,
            String lastFailure) {

        static SpiPackageItem of(PackageStatus s, RecentCalls.Stats stats, Set<String> disabled) {
            RecentCalls.LastFailure last = stats.lastFailure();
            return new SpiPackageItem(
                    s.code(),
                    s.version(),
                    s.type(),
                    s.critical(),
                    s.state().name(),
                    disabled.contains(s.code()),
                    s.source(),
                    s.providers(),
                    s.error(),
                    s.updatedAt(),
                    stats.calls(),
                    stats.failures(),
                    stats.failureRate(),
                    last == null ? null : last.at(),
                    last == null ? null : last.spi() + " · " + last.outcome());
        }
    }

    /**
     * @param confirmCode 关键包停用时必填，须与包编码一致（二次确认）
     * @param reason 原因（可选，进审计）
     */
    record SpiPackageActionRequest(String confirmCode, String reason) {}

    /** @param parentCode 根为空 @param configured 配置里给这个身份声明了配置 */
    record SpiIdentityItem(
            String code,
            String name,
            String parentCode,
            String status,
            int version,
            Instant updatedAt,
            boolean configured) {}

    /** @param from 这一项取自哪个身份（当前身份自己声明的即为它自己） */
    record SpiConfigEntry(String path, String value, String from, boolean inherited) {}

    record SpiIdentityConfig(String code, List<String> chain, List<SpiConfigEntry> entries) {}

    record SpiCreateIdentityRequest(String code, String name, String reason) {}

    /** @param version 列表返回的版本（条件更新） */
    record SpiIdentityStatusRequest(Integer version, String reason) {}

    record SpiIdentityStatusResult(String code, String status, int version) {}

    @Operation(operationId = "spiListPackages", summary = "SPI 包列表（本实例：状态、版本、最近错误、近一小时调用量与失败率）")
    @GetMapping("/packages")
    @RequirePermission(Permissions.SPI_READ)
    List<SpiPackageItem> packages() {
        Set<String> disabled = stateStore.disabled();
        List<SpiPackageItem> out = new java.util.ArrayList<>();
        // 平台默认包（R3）：平台模块里的扩展实现收成的业务包，挂根身份 2c、随平台构建，不在包目录里；固定启用、不能停用
        if (platformPackage.getIfAvailable() != null) {
            out.add(SpiPackageItem.of(
                    new PackageStatus(
                            PlatformDefaultPackage.NAME,
                            null,
                            "built-in",
                            PLATFORM_TYPE,
                            false,
                            PackageStatus.State.ACTIVE,
                            List.of(),
                            null,
                            null),
                    spi.recentCalls(PlatformDefaultPackage.NAME),
                    Set.of()));
        }
        spi.packages().stream()
                .map(s -> SpiPackageItem.of(s, spi.recentCalls(s.code()), disabled))
                .forEach(out::add);
        return out;
    }

    @Operation(operationId = "spiDisablePackage", summary = "停用包（写停用清单与审计；本实例立即生效、其他实例约 15 秒内，重启后保持；关键包须带 confirmCode）")
    @PostMapping("/packages/{code}/disable")
    @RequirePermission(Permissions.SPI_MANAGE)
    SpiPackageItem disable(
            @PathVariable String code,
            @RequestBody(required = false) SpiPackageActionRequest req,
            HttpServletRequest http) {
        PackageStatus status = loaded(code);
        if (status.critical() && (req == null || !code.equals(req.confirmCode()))) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.spiCriticalConfirm"));
        }
        return setDisabled(status, true, req, http);
    }

    @Operation(operationId = "spiEnablePackage", summary = "重新启用包（移出停用清单并记审计；加载失败的包不能在这里启用）")
    @PostMapping("/packages/{code}/enable")
    @RequirePermission(Permissions.SPI_MANAGE)
    SpiPackageItem enable(
            @PathVariable String code,
            @RequestBody(required = false) SpiPackageActionRequest req,
            HttpServletRequest http) {
        return setDisabled(loaded(code), false, req, http);
    }

    private PackageStatus loaded(String code) {
        if (PlatformDefaultPackage.NAME.equals(code)) {
            throw new BizException(
                    CommonError.COMMON_CONFLICT,
                    MessageText.variant(CommonError.COMMON_CONFLICT, "webAdmin.spiPlatformPackage"));
        }
        PackageStatus status = spi.packages().stream()
                .filter(s -> s.code().equals(code))
                .findFirst()
                .orElseThrow(() -> new BizException(
                        CommonError.COMMON_NOT_FOUND,
                        MessageText.variant(CommonError.COMMON_NOT_FOUND, "webAdmin.spiPackageNotFound")));
        if (status.state() == PackageStatus.State.FAILED) {
            throw new BizException(
                    CommonError.COMMON_CONFLICT,
                    MessageText.variant(CommonError.COMMON_CONFLICT, "webAdmin.spiPackageFailed"));
        }
        return status;
    }

    private SpiPackageItem setDisabled(
            PackageStatus status, boolean disabled, SpiPackageActionRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        SpiPackageStateApi.Change change = tx.execute(s -> {
            SpiPackageStateApi.Change c = stateStore.setDisabled(status.code(), disabled, op);
            if (c.changed()) {
                Map<String, Object> detail = new LinkedHashMap<>();
                detail.put("version", status.version());
                detail.put("critical", status.critical());
                detail.put("before", String.join(",", new java.util.TreeSet<>(c.before())));
                detail.put("after", String.join(",", new java.util.TreeSet<>(c.after())));
                record(
                        http,
                        op,
                        disabled ? ACTION_PACKAGE_DISABLE : ACTION_PACKAGE_ENABLE,
                        "SPI_PACKAGE",
                        status.code(),
                        detail,
                        req == null ? null : req.reason());
            }
            return c;
        });
        // 提交后（sys_config 快照已清空）本实例立即对齐
        states.reconcile();
        PackageStatus now = spi.packages().stream()
                .filter(s -> s.code().equals(status.code()))
                .findFirst()
                .orElse(status);
        return SpiPackageItem.of(now, spi.recentCalls(now.code()), change.after());
    }

    @Operation(operationId = "spiListBizIdentities", summary = "业务身份（根在前，前端按 parentCode 组成树；后台改动其他实例最迟 30 秒生效）")
    @GetMapping("/biz-identities")
    @RequirePermission(Permissions.SPI_READ)
    List<SpiIdentityItem> identities() {
        Set<String> configured = spi.configuredIdentities();
        return identities.list().stream()
                .map(v -> new SpiIdentityItem(
                        v.code(),
                        v.name(),
                        v.parentCode(),
                        v.status(),
                        v.version(),
                        v.updatedAt(),
                        configured.contains(v.code())))
                .toList();
    }

    @Operation(operationId = "spiGetBizIdentityConfig", summary = "某业务身份合并后的配置（只读，逐项标出取自哪个身份）")
    @GetMapping("/biz-identities/{code}/config")
    @RequirePermission(Permissions.SPI_READ)
    SpiIdentityConfig identityConfig(@PathVariable String code) {
        if (!identities.exists(code)) {
            throw new BizException(ConfigError.CONFIG_BIZ_IDENTITY_NOT_FOUND);
        }
        List<String> chain = com.yuanyuan.spi.BizIdentity.of(code).chain().stream()
                .map(com.yuanyuan.spi.BizIdentity::code)
                .toList();
        List<SpiConfigEntry> entries = spi.effectiveConfig(code).stream()
                .map((EffectiveConfig.Entry e) -> new SpiConfigEntry(
                        e.path(), e.value(), e.from(), !e.from().equals(code)))
                .toList();
        return new SpiIdentityConfig(code, chain, entries);
    }

    @Operation(operationId = "spiCreateBizIdentity", summary = "新增业务身份（父身份由编码推出，须已启用；记审计）")
    @PostMapping("/biz-identities")
    @RequirePermission(Permissions.BIZ_IDENTITY_MANAGE)
    SpiIdentityItem createIdentity(@RequestBody SpiCreateIdentityRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        BizIdentityView v = tx.execute(s -> {
            BizIdentityView created = identities.create(new BizIdentityApi.CreateCommand(
                    req == null ? null : req.code(), req == null ? null : req.name(), op));
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("name", created.name());
            detail.put("parentCode", created.parentCode());
            record(
                    http,
                    op,
                    ACTION_IDENTITY_CREATE,
                    "BIZ_IDENTITY",
                    created.code(),
                    detail,
                    req == null ? null : req.reason());
            return created;
        });
        return new SpiIdentityItem(
                v.code(),
                v.name(),
                v.parentCode(),
                v.status(),
                v.version(),
                v.updatedAt(),
                spi.configuredIdentities().contains(v.code()));
    }

    @Operation(operationId = "spiDisableBizIdentity", summary = "停用业务身份（不能再产生新订单，存量单据照常；须先停用子身份；带 version；记审计）")
    @PostMapping("/biz-identities/{code}/disable")
    @RequirePermission(Permissions.BIZ_IDENTITY_MANAGE)
    SpiIdentityStatusResult disableIdentity(
            @PathVariable String code, @RequestBody SpiIdentityStatusRequest req, HttpServletRequest http) {
        return setIdentityStatus(code, false, req, http);
    }

    @Operation(operationId = "spiEnableBizIdentity", summary = "启用业务身份（父身份须启用；带 version；记审计）")
    @PostMapping("/biz-identities/{code}/enable")
    @RequirePermission(Permissions.BIZ_IDENTITY_MANAGE)
    SpiIdentityStatusResult enableIdentity(
            @PathVariable String code, @RequestBody SpiIdentityStatusRequest req, HttpServletRequest http) {
        return setIdentityStatus(code, true, req, http);
    }

    private SpiIdentityStatusResult setIdentityStatus(
            String code, boolean active, SpiIdentityStatusRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        if (req == null || req.version() == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.configVersionRequired"));
        }
        BizIdentityApi.StatusChange c = tx.execute(s -> {
            BizIdentityApi.StatusChange change =
                    identities.setStatus(new BizIdentityApi.SetStatusCommand(code, active, req.version(), op));
            if (!change.oldStatus().equals(change.newStatus())) {
                Map<String, Object> detail = new LinkedHashMap<>();
                detail.put("oldStatus", change.oldStatus());
                detail.put("newStatus", change.newStatus());
                detail.put("version", change.version());
                record(
                        http,
                        op,
                        active ? ACTION_IDENTITY_ENABLE : ACTION_IDENTITY_DISABLE,
                        "BIZ_IDENTITY",
                        code,
                        detail,
                        req.reason());
            }
            return change;
        });
        return new SpiIdentityStatusResult(c.code(), c.newStatus(), c.version());
    }

    private void record(
            HttpServletRequest http,
            long operator,
            String action,
            String targetType,
            String targetId,
            Map<String, Object> detail,
            String reason) {
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                operator,
                MerchantApi.SELF_SELLER_ID,
                action,
                targetType,
                targetId,
                detail,
                reason == null || reason.isBlank() ? null : reason.strip(),
                http.getRemoteAddr()));
    }
}
