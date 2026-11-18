package com.yuanyuan.channel.tax.application;

import com.yuanyuan.channel.tax.api.TaxProvider.GroupTax;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxAddress;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxGroup;
import com.yuanyuan.channel.tax.domain.FallbackRates;
import com.yuanyuan.channel.tax.domain.FallbackTaxCalculator;

/**
 * 备用税率表：税务的平台默认实现（SPI 规范页「迁移方案」TaxProvider 行，平台 SPI 计划 M4 步骤 3）。code {@value #CODE}，只能计算（相当于只声明
 * {@code CALCULATE}），不能提交与冲回。
 *
 * <p>进程内直接调用、不经运行时：身份没有绑定税务提供方、接入包被停用或加载失败、熔断打开、引擎超时或不可用、功能开关 {@code tax.stripe} 关闭时，
 * {@link TaxProviderService} 都走这里，保证照样收单（SPI 规范页「降级路径写在平台一侧」；Shopify Tax 在外部引擎超时时也退回本地税率表）。
 * 税率来自 sys_config（{@code tax.fallback.state-rates} 含属地 PR 11.5%、{@code tax.fallback.zip-rates}、{@code tax.registered-states} 门控），
 * 规则见 {@link FallbackTaxCalculator}，本类不改规则。
 */
public final class FallbackTaxEngineProvider {

    /** 平台默认实现的 code（报价的 provider 仍写 {@code FALLBACK}）。 */
    public static final String CODE = "fallback";

    private final TaxSettings settings;

    public FallbackTaxEngineProvider(TaxSettings settings) {
        this.settings = settings;
    }

    /** 当前的备用税率（30 秒缓存）；同一次计价里与州规定费用共用一份。 */
    FallbackRates rates() {
        return settings.fallbackRates();
    }

    /** 按备用税率估算一个分组（{@code estimated = true}，没有 calculationId）。 */
    GroupTax calculate(TaxAddress shipTo, TaxGroup group, FallbackRates rates) {
        return FallbackTaxCalculator.quote(shipTo, group, rates);
    }
}
