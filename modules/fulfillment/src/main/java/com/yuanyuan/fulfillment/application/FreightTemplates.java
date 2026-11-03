package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.fulfillment.domain.FreightCalculator;
import com.yuanyuan.fulfillment.infrastructure.FreightTemplateMapper;
import com.yuanyuan.fulfillment.infrastructure.FreightTemplateRow;
import com.yuanyuan.fulfillment.infrastructure.FreightTemplateRuleMapper;
import com.yuanyuan.fulfillment.infrastructure.FreightTemplateRuleRow;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** 运费模板读取与转换（行对象 → 计费模型）。 */
@Component
class FreightTemplates {

    static final JsonMapper JSON = JsonMapper.builder().build();

    private final FreightTemplateMapper templates;
    private final FreightTemplateRuleMapper rules;

    FreightTemplates(FreightTemplateMapper templates, FreightTemplateRuleMapper rules) {
        this.templates = templates;
        this.rules = rules;
    }

    List<FreightTemplateRuleRow> rulesOf(long templateId) {
        return rules.selectList(new QueryWrapper<FreightTemplateRuleRow>()
                .eq("template_id", templateId)
                .orderByAsc("priority", "id"));
    }

    /**
     * 行使用的模板：offer 指定且属于该卖家、配送方、启用中时用它；否则用卖家该配送方的默认模板（停用的模板计价改用默认模板）。
     * 没有可用模板返回 null。
     */
    FreightTemplateRow resolve(long sellerId, DeliveryBy deliveryBy, Long templateId) {
        if (templateId != null) {
            FreightTemplateRow t = templates.selectById(templateId);
            if (t != null && t.sellerId == sellerId && deliveryBy.equals(t.deliveryBy) && "ACTIVE".equals(t.status)) {
                return t;
            }
        }
        return templates.findDefault(sellerId, deliveryBy);
    }

    FreightCalculator.Template model(FreightTemplateRow t) {
        return new FreightCalculator.Template(
                t.id,
                FreightCalculator.ChargeMode.valueOf(t.chargeMode),
                rulesOf(t.id).stream().map(FreightTemplates::rule).toList());
    }

    static FreightCalculator.Rule rule(FreightTemplateRuleRow r) {
        return new FreightCalculator.Rule(
                r.serviceLevel,
                r.regionType,
                codes(r.regionCodes),
                Boolean.TRUE.equals(r.undeliverable),
                nz(r.firstUnit),
                nz(r.firstFee),
                nz(r.additionalUnit),
                nz(r.additionalFee),
                r.priority == null ? 0 : r.priority);
    }

    static List<String> codes(String json) {
        if (json == null || json.isBlank() || "null".equals(json)) {
            return List.of();
        }
        return JSON.readValue(json, new TypeReference<List<String>>() {});
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
