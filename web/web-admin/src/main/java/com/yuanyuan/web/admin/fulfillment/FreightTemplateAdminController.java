package com.yuanyuan.web.admin.fulfillment;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.FreightRuleDto;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.FreightTemplateDto;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台“物流与发货设置 / 运费模板”（#8）：按配送方（平台配送 / 商家配送）维护基础运费模板（固定、按重量、按件数；按服务级别与州），
 * 满额包邮属于营销。权限点 fulfillment:setting；写操作与审计同一事务。金额 {amount, currency}，单位与 id 以字符串收发。
 */
@Tag(name = "admin-freight")
@RestController
@RequestMapping("/api/admin/v1/fulfillment/freight-templates")
class FreightTemplateAdminController {

    private static final long SELLER = MerchantApi.SELF_SELLER_ID;
    private static final Pattern AMOUNT = Pattern.compile("^\\d{1,16}(\\.\\d{1,2})?$");

    private final SellerFulfillmentApi fulfillment;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    FreightTemplateAdminController(SellerFulfillmentApi fulfillment, AuditApi audit, TransactionTemplate tx) {
        this.fulfillment = fulfillment;
        this.audit = audit;
        this.tx = tx;
    }

    record FreightMoney(String amount, String currency) {}

    /** firstUnit：首重（oz）或首件；STATE 规则的 regionCodes 为州代码。 */
    record FreightRuleItem(
            @NotBlank String serviceLevel,
            @NotBlank String regionType,
            List<String> regionCodes,
            boolean undeliverable,
            @NotBlank String firstUnit,
            FreightMoney firstFee,
            String additionalUnit,
            FreightMoney additionalFee,
            int priority) {}

    record FreightTemplateItem(
            String templateId,
            String name,
            DeliveryBy deliveryBy,
            String chargeMode,
            boolean isDefault,
            String status,
            int version,
            List<FreightRuleItem> rules) {}

    /** version 修改时必填。 */
    record FreightTemplateRequest(
            @NotBlank String name,
            String deliveryBy,
            @NotBlank String chargeMode,
            boolean isDefault,
            @NotEmpty List<@Valid FreightRuleItem> rules,
            Integer version) {}

    record FreightTemplateSaved(String templateId) {}

    @Operation(summary = "运费模板列表（含已停用）")
    @RequirePermission(Permissions.FULFILLMENT_SETTING)
    @GetMapping
    List<FreightTemplateItem> list() {
        return fulfillment.listFreightTemplates(SELLER).stream()
                .map(t -> new FreightTemplateItem(
                        String.valueOf(t.id()),
                        t.name(),
                        t.deliveryBy(),
                        t.chargeMode(),
                        t.isDefault(),
                        t.status(),
                        t.version() == null ? 0 : t.version(),
                        t.rules().stream()
                                .map(FreightTemplateAdminController::item)
                                .toList()))
                .toList();
    }

    @Operation(summary = "新建运费模板")
    @RequirePermission(Permissions.FULFILLMENT_SETTING)
    @PostMapping
    FreightTemplateSaved create(@Valid @RequestBody FreightTemplateRequest req, HttpServletRequest http) {
        return save(null, req, http);
    }

    @Operation(summary = "修改运费模板（version 乐观锁，规则整体替换）")
    @RequirePermission(Permissions.FULFILLMENT_SETTING)
    @PutMapping("/{templateId}")
    FreightTemplateSaved update(
            @PathVariable String templateId, @Valid @RequestBody FreightTemplateRequest req, HttpServletRequest http) {
        if (req.version() == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.versionRequired"));
        }
        return save(id(templateId), req, http);
    }

    @Operation(summary = "停用运费模板（默认模板须先另设默认）")
    @RequirePermission(Permissions.FULFILLMENT_SETTING)
    @PostMapping("/{templateId}/disable")
    void disable(@PathVariable String templateId, HttpServletRequest http) {
        long id = id(templateId);
        long operator = Auth.admin(http).accountId();
        tx.executeWithoutResult(s -> {
            fulfillment.disableFreightTemplate(SELLER, id, operator);
            record(http, operator, "fulfillment:freight-template:disable", templateId, Map.of());
        });
    }

    private static DeliveryBy deliveryBy(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return DeliveryBy.parse(value)
                .orElseThrow(() -> new BizException(
                        FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID,
                        MessageText.variant(
                                FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "deliveryByMustBePLATFORMOr")));
    }

    private FreightTemplateSaved save(Long id, FreightTemplateRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        FreightTemplateDto dto = new FreightTemplateDto(
                id,
                SELLER,
                req.name(),
                req.chargeMode(),
                req.isDefault(),
                req.rules().stream().map(FreightTemplateAdminController::dto).toList(),
                null,
                req.version(),
                operator,
                deliveryBy(req.deliveryBy()));
        long saved = tx.execute(s -> {
            long templateId = fulfillment.saveFreightTemplate(dto);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("name", req.name());
            detail.put("chargeMode", req.chargeMode());
            detail.put("rules", req.rules().size());
            record(http, operator, "fulfillment:freight-template:save", String.valueOf(templateId), detail);
            return templateId;
        });
        return new FreightTemplateSaved(String.valueOf(saved));
    }

    static FreightRuleItem item(FreightRuleDto r) {
        return new FreightRuleItem(
                r.serviceLevel(),
                r.regionType(),
                r.regionCodes(),
                r.undeliverable(),
                plain(r.firstUnit()),
                money(r.firstFee()),
                plain(r.additionalUnit()),
                money(r.additionalFee()),
                r.priority());
    }

    static FreightRuleDto dto(FreightRuleItem r) {
        return new FreightRuleDto(
                r.serviceLevel(),
                r.regionType(),
                r.regionCodes(),
                r.undeliverable(),
                decimal(r.firstUnit()),
                parse(r.firstFee()),
                r.additionalUnit() == null || r.additionalUnit().isBlank()
                        ? BigDecimal.ZERO
                        : decimal(r.additionalUnit()),
                parse(r.additionalFee()),
                r.priority());
    }

    static FreightMoney money(Money m) {
        return m == null
                ? null
                : new FreightMoney(m.toPlainString(), m.currency().getCurrencyCode());
    }

    /** 空为 0；最多 2 位小数、只收 USD，不合法抛 FUL_FREIGHT_TEMPLATE_INVALID。 */
    static Money parse(FreightMoney m) {
        if (m == null || m.amount() == null || m.amount().isBlank()) {
            return Money.zero(SiteContext.currency());
        }
        String a = m.amount().trim();
        if (!AMOUNT.matcher(a).matches()
                || (m.currency() != null
                        && !m.currency().isBlank()
                        && !SiteContext.currencyCode().equals(m.currency()))) {
            throw new BizException(
                    FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID,
                    MessageText.variant(FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "invalidAmount"));
        }
        return Money.of(new BigDecimal(a), SiteContext.currency());
    }

    static BigDecimal decimal(String s) {
        try {
            return new BigDecimal(s.trim());
        } catch (NumberFormatException | NullPointerException e) {
            throw new BizException(
                    FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID,
                    MessageText.variant(FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "invalidNumber"));
        }
    }

    static long id(String s) {
        try {
            long v = Long.parseLong(s);
            if (v <= 0) {
                throw new NumberFormatException();
            }
            return v;
        } catch (NumberFormatException | NullPointerException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.invalidId"));
        }
    }

    private static String plain(BigDecimal v) {
        return v == null ? null : v.stripTrailingZeros().toPlainString();
    }

    private void record(
            HttpServletRequest http, long operator, String action, String targetId, Map<String, Object> detail) {
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                operator,
                SELLER,
                action,
                "FREIGHT_TEMPLATE",
                targetId,
                detail,
                null,
                http.getRemoteAddr()));
    }
}
