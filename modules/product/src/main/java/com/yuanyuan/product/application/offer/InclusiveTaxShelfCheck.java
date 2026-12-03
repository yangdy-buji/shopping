package com.yuanyuan.product.application.offer;

import com.yuanyuan.common.config.InclusiveTaxRates;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.product.infrastructure.catalog.CategoryMapper;
import com.yuanyuan.product.infrastructure.catalog.CategoryRow;
import com.yuanyuan.product.infrastructure.catalog.ProductRow;
import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 价内含税站点的上架条件（中国站 §5.8，变更 cn-#37）：产品的税码（产品覆盖类目，与下单快照同口径）在税率表 {@value InclusiveTaxRates#KEY}
 * 里有税率才能上架，与结算时税务的判定读同一份表（展示与执行共用 {@code OfferShelfPolicy}）。美国站（{@code shop.site.tax-inclusive} 关闭）不判定。
 */
@Component
class InclusiveTaxShelfCheck {

    private static final Logger log = LoggerFactory.getLogger(InclusiveTaxShelfCheck.class);

    private final boolean inclusive;
    private final SysConfig config;
    private final CategoryMapper categories;

    InclusiveTaxShelfCheck(
            @Value("${shop.site.tax-inclusive:false}") boolean inclusive, SysConfig config, CategoryMapper categories) {
        this.inclusive = inclusive;
        this.config = config;
        this.categories = categories;
    }

    /** 一批判定共用的上下文：税率表只读一次，类目按 id 缓存。不是价内含税站点时返回空。 */
    Batch batch() {
        if (!inclusive) {
            return null;
        }
        InclusiveTaxRates rates;
        try {
            rates = InclusiveTaxRates.from(config);
        } catch (RuntimeException e) {
            log.error("invalid {}, treat as empty: {}", InclusiveTaxRates.KEY, e.getMessage());
            rates = InclusiveTaxRates.empty();
        }
        return new Batch(rates);
    }

    final class Batch {
        private final InclusiveTaxRates rates;
        private final Map<Long, String> categoryTaxCodes = new HashMap<>();

        private Batch(InclusiveTaxRates rates) {
            this.rates = rates;
        }

        /** 产品为空（未绑定）时为空，不阻断。 */
        Boolean configured(ProductRow p) {
            if (p == null) {
                return null;
            }
            String code = p.taxCode;
            if ((code == null || code.isBlank()) && p.categoryId != null) {
                code = categoryTaxCodes.computeIfAbsent(p.categoryId, id -> {
                    CategoryRow c = categories.selectById(id);
                    return c == null ? null : c.taxCode;
                });
            }
            return rates.rateOf(code).isPresent();
        }
    }
}
