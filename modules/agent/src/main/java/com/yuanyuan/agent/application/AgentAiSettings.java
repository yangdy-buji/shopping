package com.yuanyuan.agent.application;

import com.yuanyuan.agent.domain.AiPricing;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.site.SiteContext;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * AI 网关的可热调参数（sys_config，每次调用现读，后台改完立即生效）与开关 {@code agent.ai}（平台 SPI 计划 N1，迁移 V202612229311）。
 *
 * <ul>
 *   <li>{@code agent.ai.model.standard} / {@code agent.ai.model.light}：档位的模型名（缺省 claude-sonnet-5-5 / claude-haiku-5-5；总控决定 X2-3）
 *   <li>{@code agent.ai.monthly-budget-usd}：月度总预算（缺省 200）；{@code agent.ai.role-budget.<角色>}：角色子预算（不配不限）
 *   <li>{@code agent.ai.price.<模型>.{input,output,cache_read,cache_write}}：每百万 token 美元；模型不在表里按表内已知模型的最高价计并 WARN
 *   <li>{@code agent.ai.batch-discount}：批量计价系数（缺省 0.5）
 * </ul>
 */
@Component
class AgentAiSettings {

    private static final Logger log = LoggerFactory.getLogger(AgentAiSettings.class);

    static final String FLAG = "agent.ai";
    static final String DEFAULT_STANDARD = "claude-sonnet-5-5";
    static final String DEFAULT_LIGHT = "claude-haiku-5-5";
    static final BigDecimal DEFAULT_MONTHLY_BUDGET = new BigDecimal("200");
    static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();
    /** 已知模型（单价表缺失时取这些模型里的最高价）。 */
    static final String[] KNOWN_MODELS = {DEFAULT_STANDARD, DEFAULT_LIGHT, "claude-opus-5-5", "claude-opus-4-8"};

    private final SysConfig config;
    private final FeatureFlags flags;
    private final Clock clock;

    AgentAiSettings(SysConfig config, FeatureFlags flags, Clock clock) {
        this.config = config;
        this.flags = flags;
        this.clock = clock;
    }

    boolean enabled() {
        return flags.isOn(FLAG);
    }

    String model(String tier) {
        return "LIGHT".equals(tier)
                ? config.getString("agent.ai.model.light", DEFAULT_LIGHT).strip()
                : config.getString("agent.ai.model.standard", DEFAULT_STANDARD).strip();
    }

    BigDecimal monthlyBudget() {
        return decimal("agent.ai.monthly-budget-usd").orElse(DEFAULT_MONTHLY_BUDGET);
    }

    Optional<BigDecimal> roleBudget(String role) {
        return decimal("agent.ai.role-budget." + role);
    }

    /** 服务端工具单价（美元 / 千次；X1-1）：{@code agent.ai.price.web-search} 缺省 10，{@code agent.ai.price.web-fetch} 缺省 0（官方只收 token）。 */
    BigDecimal webSearchPricePerThousand() {
        return decimal("agent.ai.price.web-search").orElse(new BigDecimal("10"));
    }

    BigDecimal webFetchPricePerThousand() {
        return decimal("agent.ai.price.web-fetch").orElse(BigDecimal.ZERO);
    }

    BigDecimal batchDiscount() {
        return decimal("agent.ai.batch-discount").orElse(new BigDecimal("0.5"));
    }

    /** 业务月（站点业务日时区）yyyy-MM。 */
    String month() {
        return LocalDate.now(clock.withZone(BUSINESS_ZONE)).format(DateTimeFormatter.ofPattern("yyyy-MM"));
    }

    AiPricing pricing(String model) {
        Optional<AiPricing> own = ownPricing(model);
        if (own.isPresent()) {
            return own.get();
        }
        AiPricing max = new AiPricing(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);
        for (String m : KNOWN_MODELS) {
            max = max.max(ownPricing(m).orElse(max));
        }
        if (max.input().signum() == 0) {
            // 单价表整个缺失：按迁移里 Opus 4.8 的价兜底，宁可高估也不按 0 计
            max = new AiPricing(
                    new BigDecimal("5"), new BigDecimal("25"), new BigDecimal("0.5"), new BigDecimal("6.25"));
        }
        log.warn("agent.ai price for model {} is not configured; charging the highest known price", model);
        return max;
    }

    private Optional<AiPricing> ownPricing(String model) {
        String p = "agent.ai.price." + model + ".";
        Optional<BigDecimal> in = decimal(p + "input");
        Optional<BigDecimal> out = decimal(p + "output");
        if (in.isEmpty() || out.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new AiPricing(
                in.get(),
                out.get(),
                decimal(p + "cache_read").orElse(in.get()),
                decimal(p + "cache_write").orElse(in.get().multiply(new BigDecimal("1.25")))));
    }

    private Optional<BigDecimal> decimal(String key) {
        return config.get(key).map(String::strip).filter(s -> !s.isEmpty()).flatMap(s -> {
            try {
                return Optional.of(new BigDecimal(s));
            } catch (NumberFormatException e) {
                log.warn("sys_config {} is not a decimal; ignored", key);
                return Optional.empty();
            }
        });
    }
}
