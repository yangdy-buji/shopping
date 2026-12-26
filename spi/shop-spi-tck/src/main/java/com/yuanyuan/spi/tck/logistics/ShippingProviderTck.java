package com.yuanyuan.spi.tck.logistics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.Address;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.logistics.AddressCheck;
import com.yuanyuan.spi.logistics.CreateShipmentRequest;
import com.yuanyuan.spi.logistics.DeliveryTime;
import com.yuanyuan.spi.logistics.DeliveryTimeRequest;
import com.yuanyuan.spi.logistics.LabelPort;
import com.yuanyuan.spi.logistics.Parcel;
import com.yuanyuan.spi.logistics.RateQuote;
import com.yuanyuan.spi.logistics.ShipmentDirection;
import com.yuanyuan.spi.logistics.ShipmentDraft;
import com.yuanyuan.spi.logistics.ShipmentOptions;
import com.yuanyuan.spi.logistics.ShipmentOutcome;
import com.yuanyuan.spi.logistics.ShippingCapability;
import com.yuanyuan.spi.logistics.ShippingCost;
import com.yuanyuan.spi.logistics.ShippingParty;
import com.yuanyuan.spi.logistics.ShippingProvider;
import com.yuanyuan.spi.logistics.ShippingReasons;
import com.yuanyuan.spi.logistics.WebhookRequest;
import com.yuanyuan.spi.tck.ContractSpec;
import com.yuanyuan.spi.tck.PackageTck;
import com.yuanyuan.spi.tck.tax.TaxEngineProviderTck;
import com.yuanyuan.spi.tck.tax.TaxStubServer;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Request;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * 物流契约的 TCK（平台 SPI 计划 M3 步骤 1）。包的 {@code <Code>ShippingProviderTckTest} 继承本类，交出一个按场景应答的「供应商」与一对签名正确 /
 * 错误的 webhook：
 *
 * <ul>
 *   <li>能力与端口一致（{@link #SPEC}，基类检查）：声明 LABEL / RETURN_LABEL / VOID 必须有面单端口，RATE 比价端口，TRACKING 轨迹端口，
 *       HANDOVER 交接端口，ADDRESS 地址校验端口，DELIVERY_TIME 预计送达端口，SHIPPING_COST 实际运费端口；TRACKING_PUSH 不对应端口（webhook 端口必备）
 *   <li>购买面单：402 → 被拒（INSUFFICIENT_BALANCE）、地址类 422 → 被拒（ADDRESS_INVALID）、其他 422 → 被拒（CARRIER_REJECTED），都是结果不抛异常；
 *       超时与 5xx → {@code UNKNOWN_OUTCOME}
 *   <li>查已购：没买到（404）返回空，渠道故障抛异常（绝不能当成「没买到」，否则平台会再买一张）
 *   <li>地址校验：400、404、422 → {@code INVALID_REQUEST}（不计入熔断）；401 → AUTH_FAILED、429 → RATE_LIMITED、5xx → RETRYABLE（计入）
 *   <li>预计送达与实际运费（契约 1.4）：正常场景有结果且合理，5xx、超时、401、429 抛分类正确的异常，不返回“没有结果”
 *   <li>webhook 错签名与未配置密钥 → {@code INVALID_REQUEST}（WEBHOOK_SIGNATURE_INVALID）
 *   <li>凭证不齐时 health 为 DOWN，齐全时 UP，且 health 不访问外部系统
 * </ul>
 *
 * 录制服务器沿用税务 TCK 的 {@link TaxStubServer}（设了线程池，支持断开与延迟应答）；上下文用 {@link TaxEngineProviderTck#callContext}。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class ShippingProviderTck extends PackageTck {

    /** 物流契约的能力 → 端口。 */
    public static final ContractSpec<ShippingProvider> SPEC = ContractSpec.of(ShippingProvider.class)
            .port("rates", ShippingProvider::rates, names(ShippingCapability.RATE))
            .port(
                    "labels",
                    ShippingProvider::labels,
                    names(ShippingCapability.LABEL, ShippingCapability.RETURN_LABEL, ShippingCapability.VOID))
            .port("tracking", ShippingProvider::tracking, names(ShippingCapability.TRACKING))
            .port("handover", ShippingProvider::handover, names(ShippingCapability.HANDOVER))
            .port("addresses", ShippingProvider::addresses, names(ShippingCapability.ADDRESS))
            .port("deliveryTimes", ShippingProvider::deliveryTimes, names(ShippingCapability.DELIVERY_TIME))
            .port("costs", ShippingProvider::costs, names(ShippingCapability.SHIPPING_COST))
            .capability(names(ShippingCapability.TRACKING_PUSH))
            .build();

    /** 「供应商」要模拟的场景（对场景切换后的下一个请求生效）。 */
    public enum Scenario {
        /** 正常应答：比价至少一个报价，购买返回已购运单，查已购返回已购，地址可投递。 */
        OK,
        /** 402 余额不足。 */
        INSUFFICIENT_BALANCE,
        /** 422 收件地址无效。 */
        ADDRESS_INVALID,
        /** 422 承运商拒收（地址以外）。 */
        CARRIER_REJECTED,
        /** 运单不存在 / 未购买（404）。 */
        NOT_FOUND,
        /** 400 请求非法。 */
        BAD_REQUEST,
        /** 401。 */
        AUTH_FAILED,
        /** 429。 */
        RATE_LIMITED,
        /** 500。 */
        SERVER_ERROR
    }

    /** 寄件人（TCK 固定）。 */
    public static final ShippingParty FROM = new ShippingParty(
            "Shipping Dept",
            "Yuanyuan",
            new Address("7901 Oakport St", null, "Oakland", "CA", "94621", "US"),
            "5105550100",
            null,
            false);

    /** 收件人（TCK 固定）。 */
    public static final ShippingParty TO = new ShippingParty(
            "Jane Doe", null, new Address("1 Main St", null, "Austin", "TX", "78701", "US"), "5125550100", null, true);

    /** 预计送达用例的揽收时间（2026-12-24 18:00 北京时间）；OK 场景应答的送达时间须晚于它。 */
    public static final Instant PICKUP_AT = Instant.parse("2026-12-24T10:00:00Z");

    /** 实际运费用例查的运单号。 */
    public static final String COST_TRACKING_NO = "SF1000000000001";

    private TaxStubServer server;

    // ---------------------------------------------------------------- 可选钩子（中国站 C3-3a，cn-#33；缺省保持原检查）

    /** 寄件人；缺省 {@link #FROM}（美国地址）。中国的包换成中国地址。 */
    protected ShippingParty sender() {
        return FROM;
    }

    /** 收件人；缺省 {@link #TO}。 */
    protected ShippingParty recipient() {
        return TO;
    }

    /** 已购面单的邮资币种；缺省美元。 */
    protected Currency postageCurrency() {
        return Money.USD;
    }

    /**
     * 购买按幂等键幂等（同一幂等键再买返回同一张面单，如快递鸟的订单编号）：为真时改查「再买一次得到同一运单号」，查已购必须抛异常
     * （不支持也不能返回空，否则平台会当成没买到）。
     */
    protected boolean purchasesAreIdempotent() {
        return false;
    }

    /** 供应商会推送事件；为假（契约 1.4，如只查时效与运费的顺丰）时改查「任何推送都按验签失败拒绝」，{@link #webhook} 可返回任意请求。 */
    protected boolean receivesWebhooks() {
        return true;
    }

    /** 供应商有预付余额（会因余额不足拒单）；月结的供应商（顺丰）返回假，不查这一种拒单。 */
    protected boolean hasPrepaidBalance() {
        return true;
    }

    /** 推送没有签名、解析时要向供应商回查（顺丰）：合法推送允许发请求，被拒的推送仍不许。 */
    protected boolean confirmsPushesByQuery() {
        return false;
    }

    // ---------------------------------------------------------------- 包测试实现

    /** 指向录制服务器的连接参数（base-url、超时等）；{@code timeout} 为包内单次请求的读超时。 */
    protected abstract Map<String, String> settings(String baseUrl, Duration timeout);

    /** 齐全的凭证（测试值，含 webhook 密钥）。 */
    protected abstract Map<String, String> credentials();

    /** 按场景应答一个请求。 */
    protected abstract Response respond(Request request, Scenario scenario);

    /** 一个合法事件：{@code validSignature} 为真时用 {@link #credentials()} 里的 webhook 密钥签名，否则签名不对。 */
    protected abstract WebhookRequest webhook(boolean validSignature);

    // ---------------------------------------------------------------- 基类

    @Override
    protected List<ContractSpec<?>> contractSpecs() {
        return List.of(SPEC);
    }

    protected final ShippingProvider provider() {
        List<ShippingProvider> found = packageUnderTest().providers().stream()
                .filter(ShippingProvider.class::isInstance)
                .map(ShippingProvider.class::cast)
                .toList();
        assertThat(found).as("shipping providers registered in the package").hasSize(1);
        return found.getFirst();
    }

    protected final TaxStubServer server() {
        if (server == null) {
            server = new TaxStubServer();
        }
        return server;
    }

    protected final CallContext ctx() {
        return ctx(credentials(), Duration.ofSeconds(2));
    }

    protected final CallContext ctx(Map<String, String> credentials, Duration timeout) {
        return TaxEngineProviderTck.callContext(credentials, settings(server().baseUrl(), timeout));
    }

    protected final void scenario(Scenario s) {
        server().clear();
        server().respondWith(r -> respond(r, s));
    }

    /** 1 磅以内、带签收与保价、候选不限的正向包裹。 */
    public static ShipmentDraft draft() {
        return new ShipmentDraft(
                FROM,
                TO,
                new Parcel(new BigDecimal("12"), new BigDecimal("10"), new BigDecimal("8"), new BigDecimal("4"), null),
                ShipmentDirection.OUTBOUND,
                List.of(),
                new ShipmentOptions(true, Money.usd("150.00"), null, false, null));
    }

    /** 同 {@link #draft()}，收发件人取 {@link #sender()} / {@link #recipient()}。 */
    protected final ShipmentDraft packageDraft() {
        ShipmentDraft d = draft();
        return new ShipmentDraft(sender(), recipient(), d.parcel(), d.direction(), d.candidateServices(), d.options());
    }

    @BeforeEach
    void resetServer() {
        scenario(Scenario.OK);
    }

    @AfterAll
    void stopServer() {
        if (server != null) {
            server.close();
        }
    }

    @Test
    public void descriptorIsShippingProvider() {
        CapabilityProvider p = provider();
        assertThat(p).isInstanceOf(ShippingProvider.class);
        assertThat(provider().webhooks()).as("webhook port is mandatory").isNotNull();
        if (p.descriptor().declares(ShippingCapability.LABEL.name())) {
            assertThat(provider().labels()).as("LABEL needs labels()").isPresent();
        }
    }

    @Test
    public void purchaseRejectionsAreResultsNotErrors() {
        if (!declares(ShippingCapability.LABEL)) {
            return;
        }
        if (hasPrepaidBalance()) {
            assertThat(rejection(Scenario.INSUFFICIENT_BALANCE)).isEqualTo(ShippingReasons.INSUFFICIENT_BALANCE);
        }
        assertThat(rejection(Scenario.ADDRESS_INVALID)).isEqualTo(ShippingReasons.ADDRESS_INVALID);
        assertThat(rejection(Scenario.CARRIER_REJECTED)).isEqualTo(ShippingReasons.CARRIER_REJECTED);
    }

    @Test
    public void purchaseOutagesAreUnknownOutcomes() {
        if (!declares(ShippingCapability.LABEL)) {
            return;
        }
        CreateShipmentRequest request = request();
        scenario(Scenario.SERVER_ERROR);
        assertThat(purchaseError(ctx(), request).kind()).as("5xx").isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);

        server().clear();
        server().respondWith(r -> respond(r, Scenario.OK).delayed(Duration.ofMillis(1200)));
        assertThat(purchaseError(ctx(credentials(), Duration.ofMillis(300)), request)
                        .kind())
                .as("timeout")
                .isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);
    }

    @Test
    public void purchaseSucceedsAndCanBeFoundAgain() {
        if (!declares(ShippingCapability.LABEL)) {
            return;
        }
        LabelPort labels = provider().labels().orElseThrow();
        CreateShipmentRequest request = request();
        ShipmentOutcome outcome = labels.createShipment(ctx(), request);
        assertThat(outcome).isInstanceOf(ShipmentOutcome.Purchased.class);
        var label = ((ShipmentOutcome.Purchased) outcome).label();
        assertThat(label.trackingNo()).isNotBlank();
        assertThat(label.postage().currency()).isEqualTo(postageCurrency());
        if (purchasesAreIdempotent()) {
            scenario(Scenario.OK);
            ShipmentOutcome again = labels.createShipment(ctx(), request);
            assertThat(again).isInstanceOf(ShipmentOutcome.Purchased.class);
            assertThat(((ShipmentOutcome.Purchased) again).label().trackingNo()).isEqualTo(label.trackingNo());
            return;
        }
        assertThat(labels.findPurchased(ctx(), label.providerShipmentId())).isPresent();
    }

    @Test
    public void findPurchasedIsEmptyOnlyWhenNothingWasBought() {
        if (!declares(ShippingCapability.LABEL)) {
            return;
        }
        LabelPort labels = provider().labels().orElseThrow();
        if (purchasesAreIdempotent()) {
            assertThat(catchThrowableOfType(SpiException.class, () -> labels.findPurchased(ctx(), "shp_tck")))
                    .as("idempotent purchases: findPurchased must throw, never return empty")
                    .isNotNull();
            return;
        }
        scenario(Scenario.NOT_FOUND);
        assertThat(labels.findPurchased(ctx(), "shp_tck_missing")).isEmpty();
        scenario(Scenario.SERVER_ERROR);
        SpiException e = catchThrowableOfType(SpiException.class, () -> labels.findPurchased(ctx(), "shp_tck"));
        assertThat(e).as("an outage must not look like 'not bought'").isNotNull();
        server().clear();
        server().respondWith(r -> Response.drop());
        assertThat(catchThrowableOfType(SpiException.class, () -> labels.findPurchased(ctx(), "shp_tck")))
                .as("network error")
                .isNotNull();
    }

    @Test
    public void addressVerificationBadRequestsAreNotOutages() {
        if (!declares(ShippingCapability.ADDRESS)) {
            return;
        }
        assertThat(provider().addresses().orElseThrow().verify(ctx(), check()).deliverable())
                .isTrue();
        for (Scenario s : List.of(Scenario.BAD_REQUEST, Scenario.NOT_FOUND, Scenario.ADDRESS_INVALID)) {
            assertThat(addressError(s).kind()).as(s.name()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
        }
        assertThat(addressError(Scenario.AUTH_FAILED).kind()).isEqualTo(SpiException.Kind.AUTH_FAILED);
        assertThat(addressError(Scenario.RATE_LIMITED).kind()).isEqualTo(SpiException.Kind.RATE_LIMITED);
        assertThat(addressError(Scenario.SERVER_ERROR).kind()).isEqualTo(SpiException.Kind.RETRYABLE);
    }

    @Test
    public void deliveryTimeIsAnEstimateOrAnError() {
        if (!declares(ShippingCapability.DELIVERY_TIME)) {
            return;
        }
        DeliveryTimeRequest q = new DeliveryTimeRequest(
                new DeliveryTimeRequest.Place(
                        sender().address().state(), sender().address().city()),
                new DeliveryTimeRequest.Place(
                        recipient().address().state(), recipient().address().city()),
                PICKUP_AT,
                new BigDecimal("12"));
        DeliveryTime t =
                provider().deliveryTimes().orElseThrow().estimate(ctx(), q).orElseThrow();
        assertThat(provider().carriers()).contains(t.carrierCode());
        assertThat(t.earliest()).isAfter(PICKUP_AT);
        assertThat(t.latest()).isAfterOrEqualTo(t.earliest());
        assertOutages(ctx -> provider().deliveryTimes().orElseThrow().estimate(ctx, q));
    }

    @Test
    public void shippingCostIsAnAmountOrAnError() {
        if (!declares(ShippingCapability.SHIPPING_COST)) {
            return;
        }
        String carrier = provider().carriers().iterator().next();
        ShippingCost c = provider()
                .costs()
                .orElseThrow()
                .query(ctx(), carrier, COST_TRACKING_NO)
                .orElseThrow();
        assertThat(c.carrierCode()).isEqualTo(carrier);
        assertThat(c.trackingNo()).isEqualTo(COST_TRACKING_NO);
        assertThat(c.total().currency()).isEqualTo(postageCurrency());
        assertThat(c.total().amount()).isPositive();
        scenario(Scenario.NOT_FOUND);
        assertThat(provider().costs().orElseThrow().query(ctx(), carrier, COST_TRACKING_NO))
                .as("not billed yet")
                .isEmpty();
        assertOutages(ctx -> provider().costs().orElseThrow().query(ctx, carrier, COST_TRACKING_NO));
    }

    /** 渠道故障要抛出来，不能看起来像「没有结果」。 */
    private void assertOutages(Consumer<CallContext> call) {
        Map<Scenario, SpiException.Kind> expected = Map.of(
                Scenario.AUTH_FAILED, SpiException.Kind.AUTH_FAILED,
                Scenario.RATE_LIMITED, SpiException.Kind.RATE_LIMITED,
                Scenario.SERVER_ERROR, SpiException.Kind.RETRYABLE);
        expected.forEach((s, kind) -> {
            scenario(s);
            SpiException e = catchThrowableOfType(SpiException.class, () -> call.accept(ctx()));
            assertThat(e).as(s.name()).isNotNull();
            assertThat(e.kind()).as(s.name()).isEqualTo(kind);
        });
        server().clear();
        server().respondWith(r -> respond(r, Scenario.OK).delayed(Duration.ofMillis(1200)));
        assertThat(catchThrowableOfType(
                        SpiException.class, () -> call.accept(ctx(credentials(), Duration.ofMillis(300)))))
                .as("timeout")
                .isNotNull();
    }

    @Test
    public void webhookWithWrongSignatureOrNoSecretIsRejected() {
        if (!receivesWebhooks()) {
            SpiException any = catchThrowableOfType(
                    SpiException.class, () -> provider().webhooks().parseAll(ctx(), webhook(true)));
            assertThat(any).isNotNull();
            assertThat(any.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
            assertThat(any.reasonCode()).contains(ShippingReasons.WEBHOOK_SIGNATURE_INVALID);
            assertThat(server().requests()).isEmpty();
            return;
        }
        assertThat(provider().webhooks().parse(ctx(), webhook(true)).providerEventId())
                .isNotBlank();
        assertThat(provider().webhooks().parseAll(ctx(), webhook(true)).notifications())
                .as("parseAll (contract 1.1)")
                .isNotEmpty()
                .allSatisfy(n -> assertThat(n.providerEventId()).isNotBlank());
        if (confirmsPushesByQuery()) {
            scenario(Scenario.OK);
        }
        SpiException wrong = catchThrowableOfType(
                SpiException.class, () -> provider().webhooks().parse(ctx(), webhook(false)));
        assertThat(wrong).isNotNull();
        assertThat(wrong.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
        assertThat(wrong.reasonCode()).contains(ShippingReasons.WEBHOOK_SIGNATURE_INVALID);
        SpiException noSecret = catchThrowableOfType(
                SpiException.class,
                () -> provider().webhooks().parse(ctx(Map.of(), Duration.ofSeconds(2)), webhook(true)));
        assertThat(noSecret).isNotNull();
        assertThat(noSecret.reasonCode()).contains(ShippingReasons.WEBHOOK_SIGNATURE_INVALID);
        assertThat(server().requests()).isEmpty();
    }

    @Test
    public void healthFollowsCredentialsWithoutCallingTheProvider() {
        ShippingProvider p = provider();
        assertThat(p.health(ctx()).state()).isEqualTo(HealthStatus.State.UP);
        assertThat(p.health(ctx(Map.of(), Duration.ofSeconds(2))).state()).isEqualTo(HealthStatus.State.DOWN);
        assertThat(server().requests()).isEmpty();
    }

    // ---------------------------------------------------------------- 工具

    /** 先在正常场景下比价拿到报价引用，再带着它购买（场景只影响购买这一次请求）。 */
    private CreateShipmentRequest request() {
        scenario(Scenario.OK);
        if (!declares(ShippingCapability.RATE)) {
            // 不比价的供应商（快递鸟）：不带报价引用
            return new CreateShipmentRequest("tck-key-1", packageDraft(), null, "PDF", "PKG-TCK");
        }
        List<RateQuote> rates = provider().rates().orElseThrow().quote(ctx(), packageDraft());
        assertThat(rates).as("rates in the OK scenario").isNotEmpty();
        return new CreateShipmentRequest(
                "tck-key-1", packageDraft(), rates.getFirst().rateId(), "PDF", "PKG-TCK");
    }

    private String rejection(Scenario s) {
        CreateShipmentRequest request = request();
        scenario(s);
        ShipmentOutcome o = provider().labels().orElseThrow().createShipment(ctx(), request);
        assertThat(o).as(s.name()).isInstanceOf(ShipmentOutcome.Rejected.class);
        return ((ShipmentOutcome.Rejected) o).reason();
    }

    private SpiException purchaseError(CallContext ctx, CreateShipmentRequest request) {
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> provider().labels().orElseThrow().createShipment(ctx, request));
        assertThat(e).as("createShipment should throw SpiException").isNotNull();
        return e;
    }

    private SpiException addressError(Scenario s) {
        scenario(s);
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> provider().addresses().orElseThrow().verify(ctx(), check()));
        assertThat(e).as("verify should throw SpiException in " + s).isNotNull();
        return e;
    }

    private AddressCheck check() {
        return new AddressCheck("Jane Doe", "5125550100", recipient().address());
    }

    private boolean declares(ShippingCapability c) {
        return provider().descriptor().declares(c.name());
    }

    private static String[] names(ShippingCapability... caps) {
        return Stream.of(caps).map(Enum::name).toArray(String[]::new);
    }
}
