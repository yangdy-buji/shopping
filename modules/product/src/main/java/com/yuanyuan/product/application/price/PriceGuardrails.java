package com.yuanyuan.product.application.price;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.product.api.GuardrailScope;
import com.yuanyuan.product.domain.price.Guardrail;
import com.yuanyuan.product.infrastructure.price.PriceGuardrailMapper;
import com.yuanyuan.product.infrastructure.price.PriceGuardrailRow;
import java.util.List;
import org.springframework.stereotype.Component;

/** 护栏读取（表很小，每次全量读取，不缓存：改护栏即时生效）。 */
@Component
class PriceGuardrails {

    private final PriceGuardrailMapper mapper;

    PriceGuardrails(PriceGuardrailMapper mapper) {
        this.mapper = mapper;
    }

    List<PriceGuardrailRow> rows() {
        return mapper.selectList(null);
    }

    List<Guardrail> all() {
        return rows().stream().map(PriceGuardrails::toDomain).toList();
    }

    static Guardrail toDomain(PriceGuardrailRow r) {
        return new Guardrail(
                GuardrailScope.valueOf(r.scope),
                r.scopeId,
                r.minPrice == null ? null : Money.of(r.minPrice, SiteContext.currency()),
                r.maxPrice == null ? null : Money.of(r.maxPrice, SiteContext.currency()),
                r.maxDropPct,
                r.maxRisePct,
                r.minMarginPct,
                Boolean.TRUE.equals(r.requireApproval));
    }
}
