package com.yuanyuan.spi.tck.instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.Address;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.instant.CallbackPort;
import com.yuanyuan.spi.instant.CancelInstantOrderRequest;
import com.yuanyuan.spi.instant.CreateInstantOrderRequest;
import com.yuanyuan.spi.instant.GeoPoint;
import com.yuanyuan.spi.instant.InstantCancelResult;
import com.yuanyuan.spi.instant.InstantCapability;
import com.yuanyuan.spi.instant.InstantCouriers;
import com.yuanyuan.spi.instant.InstantDraft;
import com.yuanyuan.spi.instant.InstantItem;
import com.yuanyuan.spi.instant.InstantOrder;
import com.yuanyuan.spi.instant.InstantOrderOutcome;
import com.yuanyuan.spi.instant.InstantParty;
import com.yuanyuan.spi.instant.InstantProvider;
import com.yuanyuan.spi.instant.InstantQuoteRequest;
import com.yuanyuan.spi.instant.InstantQuotes;
import com.yuanyuan.spi.instant.InstantReasons;
import com.yuanyuan.spi.instant.InstantStatus;
import com.yuanyuan.spi.tck.ContractSpec;
import com.yuanyuan.spi.tck.PackageTck;
import com.yuanyuan.spi.tck.ai.AiModelProviderTck;
import com.yuanyuan.spi.tck.tax.TaxStubServer;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Request;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * 同城即时配送契约的 TCK（中国站，cn-#170）。包的 {@code <Code>ProviderTckTest} 继承本类，交出一个按场景应答的「配送服务」（录制服务器 {@link TaxStubServer}）：
 *
 * <ul>
 *   <li>能力与端口一致（{@link #SPEC}，基类检查）；QUOTE、ORDER、CANCEL 必须声明
 *   <li>询价：报出价的给人民币金额，报不出价的给原因；一家都没有时返回空列表，不抛异常
 *   <li>下单：受理带服务商单号；明确拒绝是 {@link InstantOrderOutcome.Rejected}，说明里没有收件人信息
 *   <li>单号用过、5xx、断开、读超时：{@code UNKNOWN_OUTCOME}（不能换号重叫）；询价、查单的同类错误可以重试
 *   <li>取消成功带违约金；已取货的返回 {@link InstantReasons#TOO_LATE}；已经取消的视为成功
 *   <li>推送：签名对的解析出两个单号与状态，签名错的拒绝；同一条推送的去重键不变
 *   <li>凭证不齐时 health 为 DOWN，齐全时 UP，且 health 不访问外部服务
 * </ul>
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class InstantProviderTck extends PackageTck {

    /** 即时配送契约的能力 → 端口。 */
    public static final ContractSpec<InstantProvider> SPEC = ContractSpec.of(InstantProvider.class)
            .port(
                    "deliveries",
                    InstantProvider::deliveries,
                    InstantCapability.QUOTE.name(),
                    InstantCapability.ORDER.name(),
                    InstantCapability.CANCEL.name())
            .port("callbacks", InstantProvider::callbacks, InstantCapability.CALLBACK.name())
            .build();

    public static final Currency CNY = Currency.getInstance("CNY");

    /** 收货人标记：toString、异常消息、拒绝说明里不得出现。 */
    public static final String RECEIVER_NAME = "TCK收货人甲";

    public static final String RECEIVER_PHONE = "13900007777";
    public static final String RECEIVER_ADDRESS = "TCK测试路 99 号";

    /** OK 场景的服务商单号、运费与骑手。 */
    public static final String PROVIDER_ORDER_NO = "TCKKDN0000001";

    public static final String CLIENT_ORDER_NO = "TCK-ID-1";
    public static final Money PRICE = Money.of("12.50", CNY);
    public static final Money PENALTY = Money.of("2.00", CNY);
    public static final String RIDER_PHONE = "13700008888";

    /** 「配送服务」要模拟的场景。 */
    public enum Scenario {
        /** 询价：顺丰同城 {@link #PRICE}，闪送超出距离；下单受理；取消成功、违约金 {@link #PENALTY}；查单为已接单、带骑手。 */
        OK,
        /** 询价一家都没有运力。 */
        NO_QUOTE,
        /** 下单被拒：余额不足，服务商说明里带着收货人姓名与电话。 */
        REJECTED,
        /** 下单单号已经用过。 */
        DUPLICATE,
        /** 取消被拒，查单为配送中。 */
        PICKED_UP,
        /** 取消被拒，查单为已取消。 */
        ALREADY_CANCELLED,
        /** 查单查无此单。 */
        NOT_FOUND,
        /** 凭证无效。 */
        AUTH_FAILED,
        /** HTTP 500。 */
        SERVER_ERROR
    }

    private TaxStubServer server;

    // ---------------------------------------------------------------- 包测试实现

    /** 指向录制服务器的连接参数；{@code timeout} 为包内单次请求的读超时。 */
    protected abstract Map<String, String> settings(String baseUrl, Duration timeout);

    /** 齐全的凭证（测试值）。 */
    protected abstract Map<String, String> credentials();

    /** 按场景应答一个请求。 */
    protected abstract Response respond(Request request, Scenario scenario);

    /** 一条“骑手已接单”的推送（单号用 {@link #PROVIDER_ORDER_NO}、{@link #CLIENT_ORDER_NO}，骑手电话 {@link #RIDER_PHONE}）。 */
    protected abstract byte[] acceptedCallback(boolean validSignature);

    // ---------------------------------------------------------------- 基类

    @Override
    protected List<ContractSpec<?>> contractSpecs() {
        return List.of(SPEC);
    }

    protected final InstantProvider provider() {
        List<InstantProvider> found = packageUnderTest().providers().stream()
                .filter(InstantProvider.class::isInstance)
                .map(InstantProvider.class::cast)
                .toList();
        assertThat(found).as("instant providers registered in the package").hasSize(1);
        return found.getFirst();
    }

    protected final TaxStubServer server() {
        if (server == null) {
            server = new TaxStubServer();
        }
        return server;
    }

    protected final CallContext ctx() {
        return ctx(credentials(), Duration.ofSeconds(5));
    }

    protected final CallContext ctx(Map<String, String> credentials, Duration timeout) {
        return AiModelProviderTck.callContext(credentials, settings(server().baseUrl(), timeout));
    }

    protected final void scenario(Scenario s) {
        server().clear();
        server().respondWith(r -> respond(r, s));
    }

    public static InstantDraft draft() {
        return new InstantDraft(
                new InstantParty(
                        "TCK门店",
                        "13800006666",
                        new Address("TCK门店路 1 号", null, "杭州市", "浙江省", null, "CN", "余杭区", "330110"),
                        new GeoPoint(new BigDecimal("120.011111"), new BigDecimal("30.281111"))),
                new InstantParty(
                        RECEIVER_NAME,
                        RECEIVER_PHONE,
                        new Address(RECEIVER_ADDRESS, null, "杭州市", "浙江省", null, "CN", "余杭区", "330110"),
                        new GeoPoint(new BigDecimal("120.022222"), new BigDecimal("30.292222"))),
                List.of(new InstantItem("收纳盒", 2, Money.of("19.90", CNY))),
                new BigDecimal("1.234"),
                null,
                null,
                null);
    }

    public static CreateInstantOrderRequest orderRequest(String clientOrderNo) {
        return new CreateInstantOrderRequest(
                clientOrderNo, draft(), InstantCouriers.SF_INTRA_CITY, null, "1234", "TCK");
    }

    private static CancelInstantOrderRequest cancelRequest() {
        return new CancelInstantOrderRequest(
                PROVIDER_ORDER_NO,
                CancelInstantOrderRequest.By.PLATFORM,
                CancelInstantOrderRequest.Reason.CHANGED_MIND,
                null);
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
    public void descriptorDeclaresTheDeliveryCapabilities() {
        InstantProvider p = provider();
        assertThat(p.descriptor().code()).isNotBlank();
        assertThat(p.descriptor().contractMajor()).isEqualTo(1);
        assertThat(p.descriptor().capabilities())
                .contains(
                        InstantCapability.QUOTE.name(),
                        InstantCapability.ORDER.name(),
                        InstantCapability.CANCEL.name());
    }

    @Test
    public void quoteListsPricesAndReasons() {
        InstantQuotes q = provider()
                .deliveries()
                .quote(
                        ctx(),
                        new InstantQuoteRequest(
                                draft(), List.of(InstantCouriers.SF_INTRA_CITY, InstantCouriers.SHANSONG)));
        assertThat(q.quotes()).hasSize(1);
        assertThat(q.quotes().getFirst().courier()).isEqualTo(InstantCouriers.SF_INTRA_CITY);
        assertThat(q.quotes().getFirst().price()).isEqualTo(PRICE);
        assertThat(q.unavailable())
                .containsExactly(new InstantQuotes.Unavailable(InstantCouriers.SHANSONG, InstantReasons.OUT_OF_RANGE));

        scenario(Scenario.NO_QUOTE);
        InstantQuotes none = provider().deliveries().quote(ctx(), new InstantQuoteRequest(draft(), null));
        assertThat(none.quotes())
                .as("nobody can deliver is a result, not an error")
                .isEmpty();
        assertThat(none.unavailable())
                .isNotEmpty()
                .allSatisfy(u -> assertThat(u.reason()).isEqualTo(InstantReasons.NO_COURIER));
    }

    @Test
    public void createReturnsTheProviderOrderNumber() {
        assertThat(provider().deliveries().create(ctx(), orderRequest(CLIENT_ORDER_NO)))
                .isEqualTo(new InstantOrderOutcome.Created(PROVIDER_ORDER_NO));
        assertThat(server().requests()).as("one request, one rider").hasSize(1);
    }

    @Test
    public void rejectionIsAResultWithoutReceiverData() {
        scenario(Scenario.REJECTED);
        InstantOrderOutcome o = provider().deliveries().create(ctx(), orderRequest(CLIENT_ORDER_NO));
        assertThat(o).isInstanceOf(InstantOrderOutcome.Rejected.class);
        assertThat(((InstantOrderOutcome.Rejected) o).reason()).isEqualTo(InstantReasons.INSUFFICIENT_BALANCE);
        assertNoReceiverData(o.toString());
    }

    @Test
    public void unclearCreateOutcomesAreNeverReportedAsRetryable() {
        for (Scenario s : List.of(Scenario.DUPLICATE, Scenario.SERVER_ERROR)) {
            scenario(s);
            assertThat(createError(ctx()).kind()).as("%s", s).isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);
        }
        server().clear();
        server().respondWith(r -> Response.drop());
        assertThat(createError(ctx()).kind()).as("dropped").isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);
        server().clear();
        server().respondWith(r -> respond(r, Scenario.OK).delayed(Duration.ofMillis(1500)));
        assertThat(createError(ctx(credentials(), Duration.ofMillis(300))).kind())
                .as("read timeout: a rider may already be on the way")
                .isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);
    }

    @Test
    public void readErrorsAreClassified() {
        scenario(Scenario.SERVER_ERROR);
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> provider().deliveries().query(ctx(), PROVIDER_ORDER_NO));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.RETRYABLE);
        scenario(Scenario.AUTH_FAILED);
        assertThat(createError(ctx()).kind()).isEqualTo(SpiException.Kind.AUTH_FAILED);
    }

    @Test
    public void cancelReportsPenaltyAndTooLate() {
        for (boolean preview : List.of(true, false)) {
            scenario(Scenario.OK);
            InstantCancelResult ok = cancel(preview);
            assertThat(ok.cancelled()).isTrue();
            assertThat(ok.penalty()).isEqualTo(PENALTY);

            scenario(Scenario.PICKED_UP);
            InstantCancelResult late = cancel(preview);
            assertThat(late.cancelled()).isFalse();
            assertThat(late.reason()).isEqualTo(InstantReasons.TOO_LATE);

            scenario(Scenario.ALREADY_CANCELLED);
            assertThat(cancel(preview).cancelled()).as("already cancelled").isTrue();
        }
    }

    private InstantCancelResult cancel(boolean preview) {
        return preview
                ? provider().deliveries().previewCancel(ctx(), cancelRequest())
                : provider().deliveries().cancel(ctx(), cancelRequest());
    }

    @Test
    public void queryReturnsStatusAndRider() {
        InstantOrder o = provider().deliveries().query(ctx(), PROVIDER_ORDER_NO).orElseThrow();
        assertThat(o.status()).isEqualTo(InstantStatus.ACCEPTED);
        assertThat(o.providerOrderNo()).isEqualTo(PROVIDER_ORDER_NO);
        assertThat(o.courier()).isEqualTo(InstantCouriers.SF_INTRA_CITY);
        assertThat(o.rider().phone()).isEqualTo(RIDER_PHONE);
        assertThat(o.toString()).doesNotContain(RIDER_PHONE);

        scenario(Scenario.NOT_FOUND);
        assertThat(provider().deliveries().query(ctx(), "TCKNONE")).isEmpty();
    }

    @Test
    public void callbacksAreVerifiedAndParsed() {
        Optional<CallbackPort> port = provider().callbacks();
        if (!provider().descriptor().declares(InstantCapability.CALLBACK.name())) {
            assertThat(port).isEmpty();
            return;
        }
        byte[] body = acceptedCallback(true);
        CallbackPort.Notice n =
                port.orElseThrow().parse(ctx(), Map.of(), body).notices().getFirst();
        assertThat(n.occurredAt()).isNotNull();
        assertThat(n.order().providerOrderNo()).isEqualTo(PROVIDER_ORDER_NO);
        assertThat(n.order().clientOrderNo()).isEqualTo(CLIENT_ORDER_NO);
        assertThat(n.order().status()).isEqualTo(InstantStatus.ACCEPTED);
        assertThat(n.order().rider().phone()).isEqualTo(RIDER_PHONE);
        assertThat(n.toString()).doesNotContain(RIDER_PHONE);
        assertThat(port.get().parse(ctx(), Map.of(), body).notices().getFirst().eventId())
                .as("resent callback keeps its event id")
                .isEqualTo(n.eventId());

        for (byte[] bad : List.of(acceptedCallback(false), new byte[0], "%%%".getBytes())) {
            SpiException e =
                    catchThrowableOfType(SpiException.class, () -> port.get().parse(ctx(), Map.of(), bad));
            assertThat(e).isNotNull();
            assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
            assertThat(e.reasonCode()).contains(InstantReasons.CALLBACK_SIGNATURE_INVALID);
        }
    }

    @Test
    public void healthFollowsCredentialsWithoutCallingTheService() {
        assertThat(provider().health(ctx()).state()).isEqualTo(HealthStatus.State.UP);
        assertThat(provider().health(ctx(Map.of(), Duration.ofSeconds(2))).state())
                .isEqualTo(HealthStatus.State.DOWN);
        assertThat(server().requests()).isEmpty();
    }

    // ---------------------------------------------------------------- 工具

    protected static void assertNoReceiverData(String text) {
        assertThat(text).doesNotContain(RECEIVER_NAME, RECEIVER_PHONE, RECEIVER_ADDRESS);
    }

    private SpiException createError(CallContext ctx) {
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> provider().deliveries().create(ctx, orderRequest(CLIENT_ORDER_NO)));
        assertThat(e).as("create should throw SpiException").isNotNull();
        assertNoReceiverData(String.valueOf(e.getMessage()));
        return e;
    }
}
