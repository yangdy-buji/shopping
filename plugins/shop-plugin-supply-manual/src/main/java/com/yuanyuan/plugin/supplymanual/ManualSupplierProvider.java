package com.yuanyuan.plugin.supplymanual;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.AdapterState;
import com.yuanyuan.spi.supply.CostBreakdown;
import com.yuanyuan.spi.supply.FulfillmentMode;
import com.yuanyuan.spi.supply.OrderPort;
import com.yuanyuan.spi.supply.PaymentMode;
import com.yuanyuan.spi.supply.PurchaseOrderRequest;
import com.yuanyuan.spi.supply.RejectReason;
import com.yuanyuan.spi.supply.RejectReasonCode;
import com.yuanyuan.spi.supply.SubmitOutcome;
import com.yuanyuan.spi.supply.SupplierCapability;
import com.yuanyuan.spi.supply.SupplierOrderRef;
import com.yuanyuan.spi.supply.SupplierOrderStatus;
import com.yuanyuan.spi.supply.SupplierOrderView;
import com.yuanyuan.spi.supply.SupplierProvider;
import com.yuanyuan.spi.supply.SupplyProfile;
import com.yuanyuan.spi.supply.SupplyReasons;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Currency;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 人工供应商（提供方 code {@code manual}，平台 SPI 计划 S4）：没有 API 的货源的兜底。只实现下单端口与 health，其余由运营在后台录入。
 *
 * <p><b>无状态</b>（SPI 规范页「业务包」）：运营录入的结果由平台写进采购单的续传状态（{@link ManualState}）后立即续传，包按状态给出结果：
 *
 * <ul>
 *   <li>空或 {@code WAITING_OPERATOR} → {@code InProgress}（{@value #POLL_MINUTES} 分钟后再来；采购单出现在后台「待接单」）；
 *   <li>{@code ACCEPTED_BY_OPERATOR} → {@code Accepted}：供应商订单号取录入值（没录为 {@code MAN-<采购单号>}），成本只有总额（录入实付，没录取预期总额）；
 *   <li>{@code REJECTED_BY_OPERATOR} → {@code Rejected}（原因码取录入值，平台按原因换源或失败）。
 * </ul>
 *
 * <p>能力只声明 {@code PARTIAL_SHIPMENT}（总控决定 S4）：不声明 {@code ORDER_LOOKUP_BY_EXTERNAL_REF}——包拿不到续传状态就查不到订单，提交结果未知时平台转人工；
 * {@code findByExternalRef} 抛 UNSUPPORTED。{@code get} / {@code getBatch} 只凭引用给出「已受理」视图（发货与签收由运营在平台录入，平台是事实来源），
 * 对账因此不会改动人工采购单。取消、改址不实现（默认 UNSUPPORTED，平台开人工拦截工单）。付款方式线下，不提供付款端口；不推送。
 */
public class ManualSupplierProvider implements SupplierProvider {

    static final String CODE = "manual";

    static final long POLL_MINUTES = 15;

    /** 引用上的标记：这是人工录入的供应商订单。 */
    static final String ATTR_CHANNEL = "channel";

    private static final SupplyProfile PROFILE = new SupplyProfile(
            EnumSet.of(SupplierCapability.PARTIAL_SHIPMENT),
            EnumSet.of(FulfillmentMode.DROPSHIP_TO_CONSUMER, FulfillmentMode.SHIP_TO_WAREHOUSE),
            EnumSet.of(PaymentMode.OFFLINE),
            Set.of(),
            Duration.ZERO);

    private final Orders orders = new Orders();

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "Manual supplier", "1.0", PROFILE.capabilityNames());
    }

    /** 恒 UP：不访问任何外部系统。 */
    @Override
    public HealthStatus health(CallContext ctx) {
        return HealthStatus.up(ctx.clock().instant());
    }

    @Override
    public SupplyProfile profile() {
        return PROFILE;
    }

    @Override
    public OrderPort orders() {
        return orders;
    }

    static SupplierOrderRef ref(String supplierOrderId, String purchaseOrderNo) {
        return new SupplierOrderRef(supplierOrderId, purchaseOrderNo, Map.of(ATTR_CHANNEL, CODE));
    }

    private static final class Orders implements OrderPort {

        @Override
        public SubmitOutcome submit(CallContext ctx, PurchaseOrderRequest req, AdapterState state) {
            Map<String, String> s = ManualState.parse(state);
            String stage = s.getOrDefault(ManualState.STAGE, ManualState.WAITING_OPERATOR);
            return switch (stage) {
                case ManualState.WAITING_OPERATOR ->
                    new SubmitOutcome.InProgress(ManualState.waiting(), Duration.ofMinutes(POLL_MINUTES));
                case ManualState.ACCEPTED_BY_OPERATOR -> accepted(req, state, s);
                case ManualState.REJECTED_BY_OPERATOR -> {
                    RejectReasonCode code = reason(s.get(ManualState.REASON_CODE));
                    yield new SubmitOutcome.Rejected(
                            state, new RejectReason(code, "MANUAL_" + code.name(), "rejected by operator"));
                }
                default ->
                    throw SpiException.invalidRequest(
                            SupplyReasons.ADAPTER_STATE_INVALID, "manual: unknown stage " + stage);
            };
        }

        private static SubmitOutcome accepted(PurchaseOrderRequest req, AdapterState state, Map<String, String> s) {
            String ext = s.get(ManualState.EXT_ORDER_ID);
            if (ext == null || ext.isBlank()) {
                ext = "MAN-" + req.purchaseOrderNo();
            }
            Money total = req.expectedTotal();
            String amount = s.get(ManualState.ACTUAL_TOTAL);
            if (amount != null && !amount.isBlank()) {
                try {
                    Currency cur = Currency.getInstance(s.getOrDefault(ManualState.CURRENCY, "USD"));
                    total = Money.of(new BigDecimal(amount), cur);
                } catch (IllegalArgumentException e) {
                    throw SpiException.invalidRequest(
                            SupplyReasons.ADAPTER_STATE_INVALID, "manual: actual total is not an amount");
                }
            }
            return new SubmitOutcome.Accepted(
                    state, List.of(ref(ext, req.purchaseOrderNo())), CostBreakdown.totalOnly(total));
        }

        private static RejectReasonCode reason(String code) {
            if (code == null) {
                return RejectReasonCode.OTHER;
            }
            try {
                return RejectReasonCode.valueOf(code);
            } catch (IllegalArgumentException e) {
                return RejectReasonCode.OTHER;
            }
        }

        /** 只凭引用：人工订单在供应商侧的进展没人知道，一律「已受理」、不带运单与成本（平台录入是事实来源）。 */
        @Override
        public SupplierOrderView get(CallContext ctx, SupplierOrderRef ref) {
            return new SupplierOrderView(
                    ref(ref.supplierOrderId(), ref.purchaseOrderNo()),
                    SupplierOrderStatus.ACCEPTED,
                    "manual",
                    null,
                    List.of(),
                    null,
                    Map.of());
        }

        /** 不声明 ORDER_BATCH_QUERY：逐单给出（不访问外部，没有调用成本）。 */
        @Override
        public List<SupplierOrderView> getBatch(CallContext ctx, List<SupplierOrderRef> refs) {
            List<SupplierOrderView> out = new ArrayList<>(refs.size());
            for (SupplierOrderRef r : refs) {
                out.add(get(ctx, r));
            }
            return out;
        }

        /** 不声明 ORDER_LOOKUP_BY_EXTERNAL_REF：无状态的包查不到订单（总控决定 S4）。 */
        @Override
        public Optional<SupplierOrderView> findByExternalRef(CallContext ctx, String purchaseOrderNo) {
            throw SpiException.unsupported("findByExternalRef");
        }
    }
}
