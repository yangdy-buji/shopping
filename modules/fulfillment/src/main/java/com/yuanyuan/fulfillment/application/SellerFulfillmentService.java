package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi;
import com.yuanyuan.fulfillment.domain.FreightCalculator;
import com.yuanyuan.fulfillment.infrastructure.FreightTemplateMapper;
import com.yuanyuan.fulfillment.infrastructure.FreightTemplateRow;
import com.yuanyuan.fulfillment.infrastructure.FreightTemplateRuleMapper;
import com.yuanyuan.fulfillment.infrastructure.FreightTemplateRuleRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 运费模板维护（管理后台“物流与发货设置 / 运费模板”）。每个卖家、每个配送方至多一个默认模板，第一个模板自动为默认；
 * 默认模板不能直接取消默认或停用（先把另一个模板设为默认）。规则整体替换；每个用到的服务级别必须有一条 ALL 兜底规则。
 */
@Service
class SellerFulfillmentService implements SellerFulfillmentApi {

    static final Set<String> DELIVERY_BY = Set.of("PLATFORM", "SELLER");
    static final Set<String> SERVICE_LEVELS = Set.of("STANDARD", "EXPEDITED");
    static final BigDecimal MAX_FEE = new BigDecimal("9999.99");

    private final FreightTemplateMapper templates;
    private final FreightTemplateRuleMapper rules;
    private final FreightTemplates reader;
    private final IdGenerator ids;
    private final Clock clock;

    SellerFulfillmentService(
            FreightTemplateMapper templates,
            FreightTemplateRuleMapper rules,
            FreightTemplates reader,
            IdGenerator ids,
            Clock clock) {
        this.templates = templates;
        this.rules = rules;
        this.reader = reader;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    @Transactional
    public long saveFreightTemplate(FreightTemplateDto t) {
        String deliveryBy = t.deliveryBy() == null || t.deliveryBy().isBlank() ? "PLATFORM" : t.deliveryBy();
        validate(t, deliveryBy);
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        long operator = t.operatorId() == null ? 0L : t.operatorId();
        FreightTemplateRow row = new FreightTemplateRow();
        row.sellerId = t.sellerId();
        row.deliveryBy = deliveryBy;
        row.name = t.name().trim();
        row.chargeMode = t.chargeMode();
        row.operatorId = operator;
        row.updatedAt = now;
        boolean makeDefault;
        if (t.id() == null) {
            makeDefault = t.isDefault() || templates.findDefault(t.sellerId(), deliveryBy) == null;
            row.id = ids.nextId();
            row.isDefault = makeDefault;
            row.status = "ACTIVE";
            row.version = 0;
            row.createdAt = now;
            templates.insert(row);
        } else {
            FreightTemplateRow current = owned(t.sellerId(), t.id());
            if (!"ACTIVE".equals(current.status)) {
                throw new BizException(FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "The template is disabled.");
            }
            if (t.version() == null) {
                throw new BizException(FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "version is required.");
            }
            boolean wasDefault = Boolean.TRUE.equals(current.isDefault);
            if (wasDefault && (!t.isDefault() || !Objects.equals(current.deliveryBy, deliveryBy))) {
                throw new BizException(
                        FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "Set another default template first.");
            }
            makeDefault = t.isDefault();
            row.id = t.id();
            row.isDefault = makeDefault;
            if (templates.updateGuarded(row, t.version()) == 0) {
                throw new BizException(FulfillmentError.FUL_FREIGHT_TEMPLATE_CONFLICT);
            }
            templates.deleteRules(row.id);
        }
        if (makeDefault) {
            templates.clearOtherDefaults(t.sellerId(), deliveryBy, row.id, now);
        }
        for (FreightRuleDto r : t.rules()) {
            FreightTemplateRuleRow rr = new FreightTemplateRuleRow();
            rr.id = ids.nextId();
            rr.templateId = row.id;
            rr.serviceLevel = r.serviceLevel();
            rr.regionType = r.regionType();
            rr.regionCodes = "STATE".equals(r.regionType())
                    ? FreightTemplates.JSON.writeValueAsString(upper(r.regionCodes()))
                    : null;
            rr.undeliverable = r.undeliverable();
            rr.firstUnit = r.firstUnit();
            rr.firstFee = amount(r.firstFee());
            rr.additionalUnit = r.additionalUnit() == null ? BigDecimal.ZERO : r.additionalUnit();
            rr.additionalFee = amount(r.additionalFee());
            rr.currency = "USD";
            rr.priority = r.priority();
            rules.insert(rr);
        }
        return row.id;
    }

    @Override
    @Transactional(readOnly = true)
    public List<FreightTemplateDto> listFreightTemplates(long sellerId) {
        List<FreightTemplateRow> rows = templates.selectList(
                new QueryWrapper<FreightTemplateRow>().eq("seller_id", sellerId).orderByAsc("delivery_by", "id"));
        List<FreightTemplateDto> result = new ArrayList<>();
        for (FreightTemplateRow r : rows) {
            List<FreightRuleDto> ruleDtos = reader.rulesOf(r.id).stream()
                    .map(x -> new FreightRuleDto(
                            x.serviceLevel,
                            x.regionType,
                            FreightTemplates.codes(x.regionCodes),
                            Boolean.TRUE.equals(x.undeliverable),
                            x.firstUnit,
                            Money.usd(x.firstFee),
                            x.additionalUnit,
                            Money.usd(x.additionalFee),
                            x.priority == null ? 0 : x.priority))
                    .toList();
            result.add(new FreightTemplateDto(
                    r.id,
                    r.sellerId,
                    r.name,
                    r.chargeMode,
                    Boolean.TRUE.equals(r.isDefault),
                    ruleDtos,
                    r.status,
                    r.version,
                    r.operatorId,
                    r.deliveryBy));
        }
        return result;
    }

    @Override
    @Transactional
    public void disableFreightTemplate(long sellerId, long templateId, long operatorId) {
        FreightTemplateRow t = owned(sellerId, templateId);
        if ("DISABLED".equals(t.status)) {
            return; // 幂等
        }
        if (Boolean.TRUE.equals(t.isDefault)) {
            throw new BizException(
                    FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, "Set another default template before disabling.");
        }
        if (templates.disable(
                        templateId, t.version, operatorId, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                == 0) {
            throw new BizException(FulfillmentError.FUL_FREIGHT_TEMPLATE_CONFLICT);
        }
    }

    private FreightTemplateRow owned(long sellerId, long id) {
        FreightTemplateRow t = templates.selectById(id);
        if (t == null || t.sellerId != sellerId) {
            throw new BizException(FulfillmentError.FUL_FREIGHT_TEMPLATE_NOT_FOUND);
        }
        return t;
    }

    static void validate(FreightTemplateDto t, String deliveryBy) {
        if (t.name() == null || t.name().isBlank() || t.name().trim().length() > 64) {
            invalid("name is required (at most 64 characters).");
        }
        if (!DELIVERY_BY.contains(deliveryBy)) {
            invalid("deliveryBy must be PLATFORM or SELLER.");
        }
        FreightCalculator.ChargeMode mode = null;
        try {
            mode = FreightCalculator.ChargeMode.valueOf(Objects.requireNonNull(t.chargeMode()));
        } catch (IllegalArgumentException | NullPointerException e) {
            invalid("chargeMode must be FIXED, BY_WEIGHT or BY_QUANTITY.");
        }
        if (t.rules() == null || t.rules().isEmpty()) {
            invalid("At least one rule is required.");
        }
        Map<String, Integer> allRules = new HashMap<>();
        for (FreightRuleDto r : t.rules()) {
            if (r.serviceLevel() == null || !SERVICE_LEVELS.contains(r.serviceLevel())) {
                invalid("serviceLevel must be STANDARD or EXPEDITED.");
            }
            if ("ALL".equals(r.regionType())) {
                allRules.merge(r.serviceLevel(), 1, Integer::sum);
            } else if ("STATE".equals(r.regionType())) {
                if (r.regionCodes() == null
                        || r.regionCodes().isEmpty()
                        || r.regionCodes().stream()
                                .anyMatch(c -> c == null
                                        || !c.trim().toUpperCase(Locale.ROOT).matches("[A-Z]{2}"))) {
                    invalid("STATE rules need two-letter state codes.");
                }
            } else {
                invalid("regionType must be ALL or STATE.");
            }
            if (!r.undeliverable()) {
                if (r.firstUnit() == null
                        || r.firstUnit().signum() < 0
                        || (mode != FreightCalculator.ChargeMode.FIXED
                                && r.firstUnit().signum() == 0)) {
                    invalid("firstUnit must be positive.");
                }
                BigDecimal first = amount(r.firstFee());
                BigDecimal add = amount(r.additionalFee());
                BigDecimal addUnit = r.additionalUnit() == null ? BigDecimal.ZERO : r.additionalUnit();
                if (first.signum() < 0 || add.signum() < 0 || addUnit.signum() < 0) {
                    invalid("Fees and units cannot be negative.");
                }
                if (first.compareTo(MAX_FEE) > 0 || add.compareTo(MAX_FEE) > 0) {
                    invalid("Fee is too large.");
                }
                if (add.signum() > 0 && addUnit.signum() == 0) {
                    invalid("additionalUnit is required when additionalFee is set.");
                }
            } else if (r.firstUnit() == null) {
                invalid("firstUnit is required.");
            }
        }
        for (FreightRuleDto r : t.rules()) {
            if (allRules.getOrDefault(r.serviceLevel(), 0) != 1) {
                invalid("Each service level needs exactly one ALL rule.");
            }
        }
    }

    private static BigDecimal amount(Money m) {
        if (m == null) {
            return BigDecimal.ZERO;
        }
        if (!Money.USD.equals(m.currency())) {
            invalid("Only USD is supported.");
        }
        return m.amount();
    }

    private static List<String> upper(List<String> codes) {
        return codes.stream()
                .map(c -> c.trim().toUpperCase(Locale.ROOT))
                .distinct()
                .toList();
    }

    private static void invalid(String message) {
        throw new BizException(FulfillmentError.FUL_FREIGHT_TEMPLATE_INVALID, message);
    }
}
