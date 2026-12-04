package com.yuanyuan.web.admin.settlement;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.config.api.ConfigAdminApi;
import com.yuanyuan.config.api.ConfigAdminApi.ConfigChange;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.report.api.TaxNexusApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * “资金与风控 / 税务配置”（管理后台 #9，变更 iteration-5 #253–#255；权限 tax:config）：已登记州、备用税率、州规定费用、Stripe Tax 开关、
 * 经济关联监控。参数仍存 sys_config / feature_flag（复用同一套校验、版本与热生效），这里只放开税务键并按结构校验，财务不需要 system:config。
 */
@Tag(name = "admin-tax-config")
@RestController
@RequestMapping("/api/admin/v1/tax")
@RequirePermission(Permissions.TAX_CONFIG)
class TaxConfigAdminController {

    static final String STRIPE_FLAG = "tax.stripe";
    private static final Set<String> KEYS = Set.of(
            "tax.registered-states",
            "tax.fallback.enabled",
            "tax.fallback.state-rates",
            "tax.fallback.zip-rates",
            "tax.fallback.freight-taxable-states",
            "tax.fallback.nontaxable-tax-codes",
            "tax.regulatory-fee.rules",
            "tax.nexus.thresholds",
            // 中国站价内含税税率表（cn-#37；后台页 C4-2d1，cn-#46）
            com.yuanyuan.common.config.InclusiveTaxRates.KEY);

    private static final java.util.regex.Pattern TAX_CODE = java.util.regex.Pattern.compile("^txcd_\\d{8}$");

    private final ConfigAdminApi configs;
    private final TaxNexusApi nexus;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    private final CatalogAdminApi catalog;

    TaxConfigAdminController(
            ConfigAdminApi configs,
            TaxNexusApi nexus,
            AuditApi audit,
            TransactionTemplate tx,
            CatalogAdminApi catalog) {
        this.catalog = catalog;
        this.configs = configs;
        this.nexus = nexus;
        this.audit = audit;
        this.tx = tx;
    }

    record TaxSettingItem(String key, String value, String description, int version) {}

    record TaxSettingsResponse(boolean stripeEnabled, int stripeVersion, List<TaxSettingItem> settings) {}

    record TaxSettingUpdate(String value, Integer version, String reason) {}

    record TaxStripeUpdate(Boolean enabled, Integer version, String reason) {}

    record TaxMoney(String amount, String currency) {}

    record TaxNexusItem(
            String state,
            TaxMoney sales,
            int orders,
            TaxMoney salesThreshold,
            Integer ordersThreshold,
            double ratio,
            String status,
            boolean registered,
            LocalDate registeredFrom) {}

    record TaxNexusResponse(LocalDate from, LocalDate to, List<TaxNexusItem> rows) {}

    @Operation(operationId = "taxGetSettings", summary = "税务参数（已登记州、备用税率、州规定费用、阈值、Stripe Tax 开关）")
    @GetMapping("/settings")
    TaxSettingsResponse settings() {
        ConfigAdminApi.FeatureFlagView stripe = configs.listFlags().stream()
                .filter(f -> STRIPE_FLAG.equals(f.key()))
                .findFirst()
                .orElse(null);
        return new TaxSettingsResponse(
                stripe != null && stripe.enabled(),
                stripe == null ? 0 : stripe.version(),
                configs.listConfigs().stream()
                        .filter(c -> KEYS.contains(c.key()))
                        .map(c -> new TaxSettingItem(c.key(), c.value(), c.description(), c.version()))
                        .toList());
    }

    @Operation(operationId = "taxUpdateSetting", summary = "修改税务参数（按结构校验、带 version、记审计；30 秒内全部实例生效）")
    @PutMapping("/settings/{key}")
    TaxSettingItem update(@PathVariable String key, @RequestBody TaxSettingUpdate r, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        if (!KEYS.contains(key)) {
            throw new BizException(com.yuanyuan.config.api.ConfigError.CONFIG_KEY_NOT_FOUND);
        }
        TaxSettingsValidator.validate(key, r.value());
        int version = version(r.version());
        ConfigChange c = tx.execute(s -> {
            ConfigChange change =
                    configs.updateConfig(new ConfigAdminApi.UpdateConfigCommand(key, r.value(), version, op));
            record(http, op, change, r.reason());
            return change;
        });
        return new TaxSettingItem(c.key(), c.newValue(), null, c.version());
    }

    @Operation(operationId = "taxUpdateStripe", summary = "Stripe Tax 开关（关闭后一律按备用税率估算并打标）")
    @PutMapping("/stripe")
    TaxSettingsResponse stripe(@RequestBody TaxStripeUpdate r, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        int version = version(r.version());
        tx.executeWithoutResult(s -> {
            ConfigChange change = configs.updateFlag(new ConfigAdminApi.UpdateFlagCommand(
                    STRIPE_FLAG, Boolean.TRUE.equals(r.enabled()), null, version, op));
            record(http, op, change, r.reason());
        });
        return settings();
    }

    @Operation(operationId = "taxNexusMonitor", summary = "经济关联监控：近 12 个月按州累计销售额与笔数")
    @GetMapping("/nexus")
    TaxNexusResponse nexus() {
        TaxNexusApi.TaxNexusReport report = nexus.monitor();
        return new TaxNexusResponse(
                report.from(),
                report.to(),
                report.rows().stream()
                        .map(x -> new TaxNexusItem(
                                x.state(),
                                new TaxMoney(x.sales().toPlainString(), SiteContext.currencyCode()),
                                x.orders(),
                                new TaxMoney(x.salesThreshold().toPlainString(), SiteContext.currencyCode()),
                                x.ordersThreshold(),
                                x.ratio().doubleValue(),
                                x.status(),
                                x.registered(),
                                x.registeredFrom()))
                        .toList());
    }

    /** @param taxCode 类目默认税码（商品未单独设置时用）；空 = 继承上级或走 Stripe 默认 */
    record TaxCodeMapping(String categoryId, String path, String name, boolean leaf, String status, String taxCode) {}

    record TaxCodeUpdate(String taxCode, String reason) {}

    @Operation(operationId = "taxListCodeMappings", summary = "商品税码映射：按后台类目（树拍平）")
    @GetMapping("/code-mappings")
    List<TaxCodeMapping> codeMappings() {
        List<TaxCodeMapping> out = new java.util.ArrayList<>();
        flatten(catalog.getCategoryTree(), "", out);
        return out;
    }

    private static void flatten(List<CatalogAdminApi.CategoryNode> nodes, String prefix, List<TaxCodeMapping> out) {
        for (CatalogAdminApi.CategoryNode n : nodes) {
            String path = prefix.isEmpty() ? n.name() : prefix + " / " + n.name();
            out.add(new TaxCodeMapping(
                    String.valueOf(n.categoryId()), path, n.name(), n.leaf(), n.status(), n.taxCode()));
            flatten(n.children(), path, out);
        }
    }

    @Operation(operationId = "taxUpdateCodeMapping", summary = "修改类目默认税码（格式 txcd_ + 8 位数字；记审计）")
    @PutMapping("/code-mappings/{categoryId}")
    TaxCodeMapping updateCodeMapping(
            @PathVariable long categoryId, @RequestBody TaxCodeUpdate r, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        String code = r.taxCode() == null ? "" : r.taxCode().strip();
        if (!code.isEmpty() && !TAX_CODE.matcher(code).matches()) {
            throw new BizException(
                    com.yuanyuan.config.api.ConfigError.CONFIG_VALUE_INVALID,
                    MessageText.variant(com.yuanyuan.config.api.ConfigError.CONFIG_VALUE_INVALID, "taxCode"));
        }
        List<TaxCodeMapping> all = new java.util.ArrayList<>();
        CatalogAdminApi.CategoryNode node = find(catalog.getCategoryTree(), categoryId);
        if (node == null) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
        tx.executeWithoutResult(s -> {
            catalog.saveCategory(new CatalogAdminApi.SaveCategoryCommand(
                    node.categoryId(),
                    node.parentId(),
                    node.name(),
                    node.sort(),
                    code.isEmpty() ? null : code,
                    node.defaultReturnPolicy(),
                    node.defaultHandlingDays(),
                    node.complianceFlags(),
                    node.shipRestriction(),
                    node.restrictedType()));
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("oldValue", node.taxCode());
            detail.put("newValue", code);
            audit.record(new AuditApi.AuditRecordCommand(
                    null,
                    "ADMIN",
                    op,
                    MerchantApi.SELF_SELLER_ID,
                    "tax:code-mapping:update",
                    "CATEGORY",
                    String.valueOf(categoryId),
                    detail,
                    r.reason() == null || r.reason().isBlank()
                            ? null
                            : r.reason().strip(),
                    http.getRemoteAddr()));
        });
        flatten(catalog.getCategoryTree(), "", all);
        return all.stream()
                .filter(m -> m.categoryId().equals(String.valueOf(categoryId)))
                .findFirst()
                .orElseThrow();
    }

    private static CatalogAdminApi.CategoryNode find(List<CatalogAdminApi.CategoryNode> nodes, long id) {
        for (CatalogAdminApi.CategoryNode n : nodes) {
            if (n.categoryId() == id) {
                return n;
            }
            CatalogAdminApi.CategoryNode hit = find(n.children(), id);
            if (hit != null) {
                return hit;
            }
        }
        return null;
    }

    private static int version(Integer v) {
        if (v == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.configVersionRequired"));
        }
        return v;
    }

    private void record(HttpServletRequest http, long op, ConfigChange c, String reason) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("oldValue", c.oldValue());
        detail.put("newValue", c.newValue());
        detail.put("version", c.version());
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                op,
                MerchantApi.SELF_SELLER_ID,
                "tax:config:update",
                c.kind(),
                c.key(),
                detail,
                reason == null || reason.isBlank() ? null : reason.strip(),
                http.getRemoteAddr()));
    }
}
