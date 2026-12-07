package com.yuanyuan.agent.application.triggers;

import com.yuanyuan.agent.api.ActionPolicyAdminApi;
import com.yuanyuan.agent.application.skills.SkillRunner;
import com.yuanyuan.agent.application.skills.TriggerSubmitter;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.event.ListenerExecutors;
import com.yuanyuan.events.supply.SupplierCostChanged;
import com.yuanyuan.product.api.PriceSellerApi;
import com.yuanyuan.product.api.PriceType;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.supply.api.BindingApi;
import com.yuanyuan.supply.api.BindingApi.BindingView;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/**
 * 成本变动后跟价的触发（平台 SPI 计划 AI1 第二批；AI 自动化页「角色 → 定价员：成本变动事件」）：订阅 {@link SupplierCostChanged}（成本暂停的
 * {@code paused = true} 由供应链规则处理，这里跳过），对每个经该货源绑定的 offer 按「保持原加价倍数」算新价（现价 × 新成本 ÷ 旧成本，分位四舍五入），
 * 幅度截到生效限额 {@code maxPctPerChange}（缺省 ±5%），变化不足 {@link #MIN_PCT} 的不提交；提交 {@code pricing.follow-cost}（来源 ROLE:pricing，
 * 起始 L1 进「待我处理」）。新价由代码算，不调 AI、不读外部文本（{@code taintedInput = false}）。开关 {@code agent.triggers} +
 * {@code agent.trigger.pricing-follow}，动作网关关闭时跳过。单件成本 = 货源成本 × 绑定的 pack_qty。
 */
@Component
public class CostChangeTrigger {

    static final String CODE = "pricing-follow";
    static final BigDecimal MIN_PCT = new BigDecimal("0.005");

    private static final Logger log = LoggerFactory.getLogger(CostChangeTrigger.class);

    private final SkillRunner runner;
    private final TriggerSubmitter submitter;
    private final PriceSellerApi prices;
    private final BindingApi bindings;
    private final ActionPolicyAdminApi policies;

    CostChangeTrigger(
            SkillRunner runner,
            TriggerSubmitter submitter,
            PriceSellerApi prices,
            BindingApi bindings,
            ActionPolicyAdminApi policies) {
        this.runner = runner;
        this.submitter = submitter;
        this.prices = prices;
        this.bindings = bindings;
        this.policies = policies;
    }

    @Async(ListenerExecutors.SLOW)
    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(SupplierCostChanged e) {
        try {
            handle(e);
        } catch (RuntimeException ex) {
            runner.count(CODE, "error");
            log.warn(
                    "cost change trigger failed for variant {}: {}",
                    e.sourceVariantId(),
                    ex.getClass().getSimpleName());
        }
    }

    /** 返回提交的条数（测试入口也用它）。 */
    public int handle(SupplierCostChanged e) {
        if (e.paused() || !runner.enabled(CODE) || !submitter.gatewayOn()) {
            runner.count(CODE, "disabled");
            return 0;
        }
        if (e.oldCost() == null || e.newCost() == null || e.oldCost().amount().signum() <= 0) {
            return 0;
        }
        BizContext biz = TriggerSubmitter.biz(e.bizCode());
        BigDecimal maxPct = policies.effectiveLimits(
                        "pricing.follow-cost", biz.identity().code())
                .getOrDefault("maxPctPerChange", new BigDecimal("0.05"));
        int submitted = 0;
        for (Long offerId : e.offerIds() == null ? java.util.List.<Long>of() : e.offerIds()) {
            Optional<BigDecimal> current = currentPrice(offerId);
            if (current.isEmpty()) {
                continue;
            }
            BigDecimal ratio = e.newCost().amount().divide(e.oldCost().amount(), 6, RoundingMode.HALF_UP);
            BigDecimal pct = ratio.subtract(BigDecimal.ONE);
            if (pct.abs().compareTo(MIN_PCT) < 0) {
                continue;
            }
            if (pct.abs().compareTo(maxPct) > 0) {
                pct = pct.signum() > 0 ? maxPct : maxPct.negate();
            }
            BigDecimal newPrice =
                    current.get().multiply(BigDecimal.ONE.add(pct)).setScale(2, RoundingMode.HALF_UP);
            int pack = packQty(offerId, e.sourceVariantId());
            Map<String, Object> input = new LinkedHashMap<>();
            input.put("offerId", offerId);
            input.put("currentPrice", current.get());
            input.put("newPrice", newPrice);
            input.put("oldCost", e.oldCost().amount().multiply(BigDecimal.valueOf(pack)));
            input.put("newCost", e.newCost().amount().multiply(BigDecimal.valueOf(pack)));
            if (submitter
                    .submitRule(
                            CODE,
                            "pricing",
                            "pricing.follow-cost",
                            biz,
                            input,
                            "pricing.follow-cost:" + e.eventId() + ":" + offerId)
                    .isPresent()) {
                submitted++;
            }
        }
        return submitted;
    }

    private Optional<BigDecimal> currentPrice(long offerId) {
        try {
            return prices.getOfferPrices(1L, offerId).lines().stream()
                    .filter(l -> l.type() == PriceType.REGULAR && "ACTIVE".equals(l.status()))
                    .map(l -> l.amount().amount())
                    .findFirst();
        } catch (BizException ex) {
            return Optional.empty();
        }
    }

    private int packQty(long offerId, long sourceVariantId) {
        return bindings.listByOffer(offerId).stream()
                .filter(b -> b.sourceVariantId() == sourceVariantId)
                .map(BindingView::packQty)
                .filter(q -> q > 0)
                .findFirst()
                .orElse(1);
    }
}
