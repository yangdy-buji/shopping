package com.yuanyuan.plugin.supplycj;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.CatalogPort;
import com.yuanyuan.spi.supply.ClaimPort;
import com.yuanyuan.spi.supply.EventTopic;
import com.yuanyuan.spi.supply.FulfillmentMode;
import com.yuanyuan.spi.supply.InventoryPort;
import com.yuanyuan.spi.supply.OrderPort;
import com.yuanyuan.spi.supply.PaymentMode;
import com.yuanyuan.spi.supply.PaymentPort;
import com.yuanyuan.spi.supply.QuotePort;
import com.yuanyuan.spi.supply.SupplierCapability;
import com.yuanyuan.spi.supply.SupplierProvider;
import com.yuanyuan.spi.supply.SupplyProfile;
import com.yuanyuan.spi.supply.TrackingPort;
import com.yuanyuan.spi.supply.WebhookPort;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * CJdropshipping 货源提供方（平台 SPI 计划 S5；供应链页「CJ 适配器实现要点」）：提供方 code {@code cj}，全部端口都提供。
 *
 * <ul>
 *   <li>连接凭证 {@code apiKey}（换 access token）、{@code openId}（webhook 验签）；参数 {@code base-url}（缺省 CJ 正式地址）、{@code qps}（缺省 1，Free 等级）、
 *       {@code daily-points}（只展示；积分经 {@code ctx.budget()} 申请）、{@code sandbox}（true 时下单带 isSandbox=1）、{@code logistic-name}（可空，缺省取
 *       报价最便宜且不超过 {@code max-delivery-days} 天的方式）、{@code relay-email}、{@code out-of-stock-codes}、{@code connect-timeout-ms}、{@code read-timeout-ms}
 *   <li>声明：目录、库存、运费、按外部单号反查、批量查询、付款前取消、可能拆单、部分发货、退款与补发索赔、余额、沙箱；不声明付款后取消、提交后改址、自带面单、
 *       退货索赔。SANDBOX 恒声明（{@code profile()} 无参且须稳定，取不到连接参数；与卡「sandbox=true 时」的差异，platform-spi #364）
 *   <li>履约模式直发消费者；付款方式预付余额；推送主题全部 7 个；webhook 应答时限 3 秒
 * </ul>
 */
public final class CjSupplierProvider implements SupplierProvider {

    public static final String CODE = "cj";

    static final SupplyProfile PROFILE = new SupplyProfile(
            EnumSet.of(
                    SupplierCapability.CATALOG_SEARCH,
                    SupplierCapability.STOCK_QUERY,
                    SupplierCapability.FREIGHT_QUOTE,
                    SupplierCapability.ORDER_LOOKUP_BY_EXTERNAL_REF,
                    SupplierCapability.ORDER_BATCH_QUERY,
                    SupplierCapability.ORDER_CANCEL_BEFORE_PAYMENT,
                    SupplierCapability.ORDER_MAY_SPLIT,
                    SupplierCapability.PARTIAL_SHIPMENT,
                    SupplierCapability.CLAIM_REFUND,
                    SupplierCapability.CLAIM_RESHIP,
                    SupplierCapability.WALLET_BALANCE,
                    SupplierCapability.WALLET_STATEMENT,
                    SupplierCapability.SANDBOX),
            Set.of(FulfillmentMode.DROPSHIP_TO_CONSUMER),
            Set.of(PaymentMode.PREPAID_WALLET),
            EnumSet.allOf(EventTopic.class),
            Duration.ofSeconds(3));

    private final CjHttp http = new CjHttp();
    private final CjQuotePort quotes = new CjQuotePort(http);
    private final CjOrderPort orders = new CjOrderPort(http, new CjSubmitFlow(quotes));
    private final CjPaymentPort payment = new CjPaymentPort(http);
    private final CjCatalogPort catalog = new CjCatalogPort(http);
    private final CjInventoryPort inventory = new CjInventoryPort(http);
    private final CjTrackingPort tracking = new CjTrackingPort(http);
    private final CjClaimPort claims = new CjClaimPort(http);
    private final CjWebhookPort webhooks = new CjWebhookPort(http);

    /** ServiceLoader 用的无参构造。 */
    public CjSupplierProvider() {}

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "CJdropshipping", "1.1", PROFILE.capabilityNames());
    }

    @Override
    public SupplyProfile profile() {
        return PROFILE;
    }

    /**
     * {@code setting/get}：UP 时说明里带 qps 等级、剩余积分、是否沙箱；{@code 1600014}（停用）、鉴权失败为 DOWN；凭证缺失时不访问外部，直接 DOWN。
     */
    @Override
    public HealthStatus health(CallContext ctx) {
        Instant now = Instant.now(ctx.clock());
        if (ctx.credentials().get("apiKey").filter(s -> !s.isBlank()).isEmpty()) {
            return HealthStatus.down("credential apiKey missing", now);
        }
        try {
            CjHttp.Session s = http.session(ctx);
            JsonNode d = s.require(s.get("settingGet", "setting/get", null, 0, false), "settingGet", false);
            JsonNode setting = d == null ? null : d.get("setting");
            String qps = CjCodec.text(setting, "qpsLimit", CjCodec.text(d, "qpsLimit", "?"));
            String points = CjCodec.text(setting, "remainingPoints", CjCodec.text(d, "remainingPoints", "?"));
            String sandbox = CjCodec.text(d, "isSandbox", CjCodec.text(d, "sandbox", "?"));
            return new HealthStatus(
                    HealthStatus.State.UP, "qps=" + qps + " points=" + points + " sandbox=" + sandbox, now);
        } catch (SpiException e) {
            return switch (e.kind()) {
                case ACCOUNT_SUSPENDED -> HealthStatus.down("cj api access disabled (1600014)", now);
                case AUTH_FAILED -> HealthStatus.down("cj authentication failed", now);
                case RATE_LIMITED, QUOTA_EXHAUSTED -> HealthStatus.degraded("cj " + e.kind(), now);
                default -> HealthStatus.down("cj " + e.kind(), now);
            };
        }
    }

    @Override
    public OrderPort orders() {
        return orders;
    }

    @Override
    public Optional<CatalogPort> catalog() {
        return Optional.of(catalog);
    }

    @Override
    public Optional<InventoryPort> inventory() {
        return Optional.of(inventory);
    }

    @Override
    public Optional<QuotePort> quotes() {
        return Optional.of(quotes);
    }

    @Override
    public Optional<PaymentPort> payment() {
        return Optional.of(payment);
    }

    @Override
    public Optional<TrackingPort> tracking() {
        return Optional.of(tracking);
    }

    @Override
    public Optional<ClaimPort> claims() {
        return Optional.of(claims);
    }

    @Override
    public Optional<WebhookPort> webhooks() {
        return Optional.of(webhooks);
    }
}
