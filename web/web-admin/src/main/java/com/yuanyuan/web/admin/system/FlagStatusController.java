package com.yuanyuan.web.admin.system;

import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.web.auth.StaffOnly;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 功能开关状态（只读，变更 iteration-5 #791）：后台页面在开关关闭时显示“未开启”说明、把会被后端拒绝的写操作置灰。任何已登录员工可读
 * （@StaffOnly，不需要 system:config）；只返回请求中、且在白名单内的键与是否开启，不返回灰度规则、说明与修改人。
 * 判定与业务执行相同：{@link FeatureFlags#isOn(String)}（空上下文，进程内 30 秒快照）。改开关仍走 {@code ConfigAdminController}。
 */
@Tag(name = "admin-system-flag-status")
@RestController
@RequestMapping("/api/admin/v1/system/flag-status")
@StaffOnly
class FlagStatusController {

    /** 一次最多查询的键数（超出部分忽略）。 */
    static final int MAX_KEYS = 20;

    /**
     * 可查询的开关（白名单）。web-admin 不引用各模块的 application 包，键名以字符串登记，来源：
     * supply.* —— supply 模块 SupplySettings、ManualFulfillmentService.FLAG_MANUAL；supply.handoff —— fulfillment 模块 SupplierHandoffService（直发交接）；inventory.supplier-warehouse —— inventory 模块
     * WarehouseAdminService；agent.assets —— agent 模块 AssetSettings；analytics.shortlink —— analytics 模块 ClickRecorder。
     */
    static final Set<String> ALLOWED = Set.of(
            "supply.enabled",
            "supply.po.submit",
            "supply.sync",
            "supply.claims",
            "supply.wallet-recon",
            "supply.manual",
            "supply.offer-sync",
            "supply.handoff",
            "inventory.supplier-warehouse",
            "agent.assets",
            "analytics.shortlink");

    private final FeatureFlags flags;

    FlagStatusController(FeatureFlags flags) {
        this.flags = flags;
    }

    /** @param enabled 当前是否开启（空上下文判定；开关不存在视为关闭） */
    record FlagStatusItem(String key, boolean enabled) {}

    @Operation(operationId = "systemFlagStatus", summary = "功能开关是否开启（任何已登录员工可读；只返回白名单内、请求中的键，忽略其他键；最多 20 个）")
    @GetMapping
    List<FlagStatusItem> status(
            @Parameter(description = "开关键，逗号分隔或重复传参，如 supply.enabled,supply.claims")
                    @RequestParam(name = "keys", required = false)
                    List<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return List.of();
        }
        Set<String> wanted = new LinkedHashSet<>();
        for (String raw : keys) {
            if (raw == null) {
                continue;
            }
            for (String part : raw.split(",")) {
                String k = part.trim();
                if (ALLOWED.contains(k) && wanted.size() < MAX_KEYS) {
                    wanted.add(k);
                }
            }
        }
        return wanted.stream().map(k -> new FlagStatusItem(k, flags.isOn(k))).toList();
    }
}
