package com.yuanyuan.web.admin.fulfillment;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.config.api.ConfigAdminApi;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.FulfillmentSettingDto;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.PackagingPresetDto;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ShippingRuleDto;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台“物流与发货设置”（#8）的发货部分：承运商与服务选择规则（出库与退货方向，整组替换，version 乐观锁）、常用箱规、
 * 自动打单开关 / 冷静期 / 打单模式 / 发货时点 / 揽收前展示运单号；当前物流提供方的切换（cn-#126）。权限点 fulfillment:setting；写操作与审计同一事务。重量与尺寸以字符串收发。
 */
@Tag(name = "admin-shipping-setting")
@RestController
@RequestMapping("/api/admin/v1/fulfillment/settings")
class ShippingSettingAdminController {

    private static final long SELLER = MerchantApi.SELF_SELLER_ID;

    private final SellerFulfillmentApi seller;
    private final AuditApi audit;
    private final TransactionTemplate tx;
    private final ConfigAdminApi config;

    ShippingSettingAdminController(
            SellerFulfillmentApi seller, AuditApi audit, TransactionTemplate tx, ConfigAdminApi config) {
        this.config = config;
        this.seller = seller;
        this.audit = audit;
        this.tx = tx;
    }

    record ShipRuleItem(
            String direction,
            int priority,
            String weightMinOz,
            String weightMaxOz,
            List<String> candidateServices,
            String strategy,
            Integer maxTransitDays,
            boolean enabled,
            List<String> addressTypes,
            List<String> hazmatClasses,
            String maxLengthIn,
            String maxGirthIn) {}

    record ShipRules(List<ShipRuleItem> rules, int version) {}

    @Operation(summary = "发货规则（出库与退货方向）")
    @RequirePermission(Permissions.FULFILLMENT_SETTING)
    @GetMapping("/rules")
    ShipRules rules() {
        var v = seller.listShippingRules(SELLER);
        return new ShipRules(
                v.rules().stream()
                        .map(r -> new ShipRuleItem(
                                r.direction(),
                                r.priority(),
                                plain(r.weightMinOz()),
                                plain(r.weightMaxOz()),
                                r.candidateServices(),
                                r.strategy(),
                                r.maxTransitDays(),
                                r.enabled(),
                                r.addressTypes(),
                                r.hazmatClasses(),
                                plain(r.maxLengthIn()),
                                plain(r.maxGirthIn())))
                        .toList(),
                v.version());
    }

    @Operation(summary = "保存发货规则（整组替换；version 不一致 FUL_SETTING_CONFLICT）")
    @RequirePermission(Permissions.FULFILLMENT_SETTING)
    @PutMapping("/rules")
    void saveRules(@RequestBody ShipRules req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        List<ShippingRuleDto> rules = req.rules() == null
                ? List.of()
                : req.rules().stream()
                        .map(r -> new ShippingRuleDto(
                                r.direction(),
                                r.priority(),
                                decimal(r.weightMinOz()),
                                decimal(r.weightMaxOz()),
                                r.candidateServices(),
                                r.strategy(),
                                r.maxTransitDays(),
                                r.enabled(),
                                r.addressTypes(),
                                r.hazmatClasses(),
                                decimal(r.maxLengthIn()),
                                decimal(r.maxGirthIn())))
                        .toList();
        tx.executeWithoutResult(s -> {
            seller.saveShippingRules(SELLER, rules, req.version(), operator);
            record(http, operator, "fulfillment:shipping-rule:save", Map.of("rules", rules.size()));
        });
    }

    record ShipPreset(
            String code,
            String name,
            String lengthIn,
            String widthIn,
            String heightIn,
            String tareWeightOz,
            String maxWeightOz,
            boolean enabled) {}

    @Operation(summary = "常用箱规")
    @RequirePermission(Permissions.FULFILLMENT_SETTING)
    @GetMapping("/packaging-presets")
    List<ShipPreset> presets() {
        return seller.listPackagingPresets(SELLER).stream()
                .map(p -> new ShipPreset(
                        p.code(),
                        p.name(),
                        plain(p.lengthIn()),
                        plain(p.widthIn()),
                        plain(p.heightIn()),
                        plain(p.tareWeightOz()),
                        plain(p.maxWeightOz()),
                        p.enabled()))
                .toList();
    }

    @Operation(summary = "保存箱规（整组替换）")
    @RequirePermission(Permissions.FULFILLMENT_SETTING)
    @PutMapping("/packaging-presets")
    void savePresets(@RequestBody List<ShipPreset> req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        List<PackagingPresetDto> presets = req.stream()
                .map(p -> new PackagingPresetDto(
                        p.code(),
                        p.name(),
                        decimal(p.lengthIn()),
                        decimal(p.widthIn()),
                        decimal(p.heightIn()),
                        decimal(p.tareWeightOz()),
                        decimal(p.maxWeightOz()),
                        p.enabled()))
                .toList();
        tx.executeWithoutResult(s -> {
            seller.savePackagingPresets(SELLER, presets, operator);
            record(http, operator, "fulfillment:packaging:save", Map.of("presets", presets.size()));
        });
    }

    record ShipSetting(
            boolean autoLabelEnabled,
            int coolingMinutes,
            String labelMode,
            String shipTrigger,
            boolean showTrackingBeforePickup,
            Boolean courierPickupEnabled,
            int version) {}

    @Operation(summary = "发货设置")
    @RequirePermission(Permissions.FULFILLMENT_SETTING)
    @GetMapping
    ShipSetting setting() {
        FulfillmentSettingDto d = seller.getSetting(SELLER);
        return new ShipSetting(
                d.autoLabelEnabled(),
                d.coolingMinutes(),
                d.labelMode(),
                d.shipTrigger(),
                d.showTrackingBeforePickup(),
                d.courierPickupEnabled(),
                d.expectedVersion());
    }

    @Operation(summary = "保存发货设置（version 乐观锁）")
    @RequirePermission(Permissions.FULFILLMENT_SETTING)
    @PutMapping
    void saveSetting(@RequestBody ShipSetting req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        tx.executeWithoutResult(s -> {
            seller.saveSetting(new FulfillmentSettingDto(
                    SELLER,
                    req.autoLabelEnabled(),
                    req.coolingMinutes(),
                    req.labelMode(),
                    req.shipTrigger(),
                    req.showTrackingBeforePickup(),
                    req.courierPickupEnabled(),
                    req.version(),
                    operator));
            record(
                    http,
                    operator,
                    "fulfillment:setting:save",
                    Map.of(
                            "autoLabel",
                            req.autoLabelEnabled(),
                            "cooling",
                            req.coolingMinutes(),
                            "trigger",
                            req.shipTrigger(),
                            "courierPickup",
                            String.valueOf(req.courierPickupEnabled())));
        });
    }

    /** @param reason 不能选的原因：MISSING_CAPABILITY / NOT_READY，能选为空 */
    record LogisticsProviderItem(String code, boolean current, boolean selectable, String reason) {}

    record LogisticsProviders(List<LogisticsProviderItem> providers, int version) {}

    record SwitchProvider(String code, int version) {}

    @Operation(summary = "本部署启用的物流提供方与当前提供方")
    @RequirePermission(Permissions.FULFILLMENT_SETTING)
    @GetMapping("/logistics-provider")
    LogisticsProviders logisticsProviders() {
        return new LogisticsProviders(
                seller.listLogisticsProviders().stream()
                        .map(p -> new LogisticsProviderItem(p.code(), p.current(), p.selectable(), p.reason()))
                        .toList(),
                config.dedicatedConfig(ConfigAdminApi.LOGISTICS_PROVIDER).version());
    }

    @Operation(summary = "切换当前物流提供方（只影响之后新打的单；version 乐观锁）")
    @RequirePermission(Permissions.FULFILLMENT_SETTING)
    @PutMapping("/logistics-provider")
    void switchLogisticsProvider(@RequestBody SwitchProvider req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        seller.requireSelectableProvider(req.code());
        String before = seller.listLogisticsProviders().stream()
                .filter(SellerFulfillmentApi.LogisticsProviderView::current)
                .map(SellerFulfillmentApi.LogisticsProviderView::code)
                .findFirst()
                .orElse("");
        tx.executeWithoutResult(s -> {
            config.updateDedicatedConfig(new ConfigAdminApi.UpdateConfigCommand(
                    ConfigAdminApi.LOGISTICS_PROVIDER, req.code(), req.version(), operator));
            record(
                    http,
                    operator,
                    "fulfillment:logistics-provider:switch",
                    Map.of("before", before, "after", req.code()));
        });
    }

    static String plain(BigDecimal v) {
        return v == null ? null : v.stripTrailingZeros().toPlainString();
    }

    static BigDecimal decimal(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(s.trim());
        } catch (NumberFormatException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.invalidNumber"));
        }
    }

    private void record(HttpServletRequest http, long operator, String action, Map<String, Object> detail) {
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                operator,
                SELLER,
                action,
                "FULFILLMENT_SETTING",
                String.valueOf(SELLER),
                detail,
                null,
                http.getRemoteAddr()));
    }
}
