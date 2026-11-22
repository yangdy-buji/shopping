package com.yuanyuan.spi.supply;

import static com.yuanyuan.spi.supply.SupplierCapability.CATALOG_SEARCH;
import static com.yuanyuan.spi.supply.SupplierCapability.CLAIM_REFUND;
import static com.yuanyuan.spi.supply.SupplierCapability.CLAIM_RESHIP;
import static com.yuanyuan.spi.supply.SupplierCapability.CLAIM_RETURN;
import static com.yuanyuan.spi.supply.SupplierCapability.FREIGHT_QUOTE;
import static com.yuanyuan.spi.supply.SupplierCapability.STOCK_QUERY;
import static com.yuanyuan.spi.supply.SupplierCapability.WALLET_BALANCE;
import static com.yuanyuan.spi.supply.SupplierCapability.WALLET_STATEMENT;

import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

/**
 * 货源提供方的声明自洽校验（纯 JDK，TCK 与平台共用；平台 SPI 计划 S2 步骤 5）。规则：
 *
 * <ul>
 *   <li>{@code descriptor().capabilities()} 与 {@code profile().capabilities()} 的名称相同；
 *   <li>目录 ↔ {@code CATALOG_SEARCH}、库存 ↔ {@code STOCK_QUERY}、运费 ↔ {@code FREIGHT_QUOTE}、索赔 ↔ 至少一项 {@code CLAIM_*}：声明了能力
 *       必须提供端口，提供了端口必须声明能力；
 *   <li>{@code WALLET_BALANCE}、{@code WALLET_STATEMENT}（契约 1.1）→ 必须提供付款端口；提供了付款端口 → 付款方式含 {@code PREPAID_WALLET} 或 {@code PAY_PER_ORDER}；
 *   <li>{@code pushTopics} 非空 ↔ 提供 webhook 端口，此时 {@code webhookAckDeadline} 为正；
 *   <li>下单端口不为空；履约模式、付款方式各至少一种。
 * </ul>
 *
 * <p>构建期由 TCK 跑（platform-spi #234 的 {@code ContractSpec} 之外的规则也在这里）；运行时加载不重复，平台可在建连接、健康检查时调用。
 */
public final class SupplyProfileValidator {

    private SupplyProfileValidator() {}

    /** 不一致时抛 {@link SpiException}（请求非法，原因码 {@link SupplyReasons#PROFILE_INCONSISTENT}），消息列出缺哪个端口。 */
    public static void validate(SupplierProvider provider) {
        List<String> v = violations(provider);
        if (!v.isEmpty()) {
            throw SpiException.invalidRequest(SupplyReasons.PROFILE_INCONSISTENT, String.join("; ", v));
        }
    }

    /** 全部违规说明（空表示自洽）。 */
    public static List<String> violations(SupplierProvider provider) {
        List<String> out = new ArrayList<>();
        SupplyProfile profile = provider.profile();
        if (profile == null) {
            out.add("profile() must not be null");
            return out;
        }
        ProviderDescriptor descriptor = provider.descriptor();
        if (descriptor != null && !descriptor.capabilities().equals(profile.capabilityNames())) {
            out.add("descriptor capabilities " + new TreeSet<>(descriptor.capabilities())
                    + " differ from profile capabilities " + new TreeSet<>(profile.capabilityNames()));
        }
        if (provider.orders() == null) {
            out.add("orders() must not be null");
        }
        Set<SupplierCapability> caps = profile.capabilities();
        port(out, caps, "catalog()", provider, SupplierProvider::catalog, EnumSet.of(CATALOG_SEARCH));
        port(out, caps, "inventory()", provider, SupplierProvider::inventory, EnumSet.of(STOCK_QUERY));
        port(out, caps, "quotes()", provider, SupplierProvider::quotes, EnumSet.of(FREIGHT_QUOTE));
        port(
                out,
                caps,
                "claims()",
                provider,
                SupplierProvider::claims,
                EnumSet.of(CLAIM_REFUND, CLAIM_RESHIP, CLAIM_RETURN));

        boolean payment = present(provider.payment());
        if (caps.contains(WALLET_BALANCE) && !payment) {
            out.add("WALLET_BALANCE is declared but payment() is empty");
        }
        if (caps.contains(WALLET_STATEMENT) && !payment) {
            out.add("WALLET_STATEMENT is declared but payment() is empty");
        }
        if (payment
                && !profile.paymentModes().contains(PaymentMode.PREPAID_WALLET)
                && !profile.paymentModes().contains(PaymentMode.PAY_PER_ORDER)) {
            out.add("payment() is provided but paymentModes has neither PREPAID_WALLET nor PAY_PER_ORDER");
        }

        boolean webhooks = present(provider.webhooks());
        if (!profile.pushTopics().isEmpty() && !webhooks) {
            out.add("pushTopics " + profile.pushTopics() + " are declared but webhooks() is empty");
        }
        if (webhooks && profile.pushTopics().isEmpty()) {
            out.add("webhooks() is provided but pushTopics is empty");
        }
        if (webhooks
                && (profile.webhookAckDeadline().isZero()
                        || profile.webhookAckDeadline().isNegative())) {
            out.add("webhooks() is provided but webhookAckDeadline is not positive");
        }
        if (profile.fulfillmentModes().isEmpty()) {
            out.add("fulfillmentModes must not be empty");
        }
        if (profile.paymentModes().isEmpty()) {
            out.add("paymentModes must not be empty");
        }
        return out;
    }

    private static void port(
            List<String> out,
            Set<SupplierCapability> caps,
            String name,
            SupplierProvider provider,
            Function<SupplierProvider, Optional<?>> accessor,
            Set<SupplierCapability> mapped) {
        boolean present = present(accessor.apply(provider));
        Set<SupplierCapability> declared = EnumSet.noneOf(SupplierCapability.class);
        for (SupplierCapability c : mapped) {
            if (caps.contains(c)) {
                declared.add(c);
            }
        }
        if (!declared.isEmpty() && !present) {
            out.add(declared + " declared but " + name + " is empty");
        }
        if (present && declared.isEmpty()) {
            out.add(name + " is provided but none of " + mapped + " is declared");
        }
    }

    private static boolean present(Optional<?> port) {
        return port != null && port.isPresent();
    }
}
