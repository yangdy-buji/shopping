package com.yuanyuan.trade.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.pricing.core.DefaultPricingEngine;
import com.yuanyuan.pricing.core.PriceStep;
import com.yuanyuan.pricing.core.PriceWarning;
import com.yuanyuan.pricing.core.PricingEngine;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.domain.DefaultOrderActionPolicy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 交易模块装配：
 * <ul>
 *   <li>计价引擎：shop-pricing-core 的 DefaultPricingEngine，交易实现的步骤（OFFER_CHECK 3、LIMIT_CHECK 5、BASE_PRICE 10、SPLIT 20、
 *       ORDER_PROMOTION 30、GIFT 35、TAX 60）只往上下文放输入，本库补落账（11 / 31 / 36 / 41 / 51 / 56 / 61）与汇总校验（90）；
 *       SUBMIT 遇阻断警告抛 TRADE_SUBMIT_BLOCKED（details：code、lineKey、reason）</li>
 *   <li>可执行操作的唯一判定（OrderActionPolicy 与 OrderActionCalculator 是同一实现）</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
class TradeConfiguration {

    @Bean
    PricingEngine pricingEngine(List<PriceStep> steps) {
        return DefaultPricingEngine.withLibrarySteps(steps, TradeConfiguration::blocked);
    }

    static BizException blocked(PriceWarning w) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("code", w.code());
        details.put("lineKey", w.lineKey() == null ? "" : w.lineKey());
        details.put("reason", w.message());
        return new BizException(
                TradeError.TRADE_SUBMIT_BLOCKED, TradeError.TRADE_SUBMIT_BLOCKED.defaultMessage(), details);
    }

    @Bean
    DefaultOrderActionPolicy orderActionPolicy(com.yuanyuan.common.config.SysConfig config) {
        return new DefaultOrderActionPolicy(() -> config.getInt("trade.address-change.max", 2));
    }
}
