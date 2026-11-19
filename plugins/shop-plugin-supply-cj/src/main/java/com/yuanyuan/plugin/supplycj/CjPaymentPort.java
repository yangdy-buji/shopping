package com.yuanyuan.plugin.supplycj;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.PaymentOutcome;
import com.yuanyuan.spi.supply.PaymentPort;
import com.yuanyuan.spi.supply.RejectReasonCode;
import com.yuanyuan.spi.supply.SupplierOrderRef;
import com.yuanyuan.spi.supply.SupplyReasons;
import com.yuanyuan.spi.supply.WalletBalance;
import java.time.Instant;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 余额付款（{@code pay/payBalanceV2}，父单号 shipmentOrderId）与余额（{@code pay/getBalance}）。
 *
 * <p>付款前先查订单详情：已付款（同一幂等键重复调用、或上次超时其实已付）直接返回 PAID（金额 = orderAmount、流水号 = shipmentOrderId，同一订单结果稳定）；
 * 应付 > expected（受理后 CJ 改价的极少情形）不付，抛 {@code BUSINESS_REJECTED(PRICE_CHANGED)}（按契约 {@code PaymentPort.pay} 的写法；卡写
 * INVALID_REQUEST，核心对两者都是停止付款并开工单，platform-spi #366）。余额不足（{@code 1604000}）是结果 INSUFFICIENT_FUNDS。付款请求超时后再查一次：
 * 已付即 PAID，否则 UNKNOWN_OUTCOME（核心同键重试，先查状态不会重复扣款）。
 */
final class CjPaymentPort implements PaymentPort {

    private final CjHttp http;

    CjPaymentPort(CjHttp http) {
        this.http = http;
    }

    @Override
    public PaymentOutcome pay(CallContext ctx, SupplierOrderRef ref, Money expected, String idempotencyKey) {
        CjHttp.Session s = http.session(ctx);
        JsonNode o = CjOrders.detail(s, ref.supplierOrderId())
                .orElseThrow(() -> SpiException.invalidRequest(SupplyReasons.NOT_FOUND, "cj order not found"));
        String status = CjCodec.upper(CjOrders.status(o));
        Money amount = CjCodec.usd(o, "orderAmount");
        if (amount == null) {
            amount = expected;
        }
        String shipments = CjCodec.text(o, "shipmentOrderId");
        if (shipments == null) {
            shipments = ref.attributes().get("shipmentOrderId");
        }
        if (CjStatusMapping.paid(status)) {
            return paid(amount, shipments, ref);
        }
        if (CjStatusMapping.cancelled(status)) {
            throw SpiException.businessRejected(RejectReasonCode.OTHER.name(), "cj order is " + status);
        }
        if (amount.greaterThan(expected)) {
            throw SpiException.businessRejected(
                    RejectReasonCode.PRICE_CHANGED.name(), "cj payable " + amount + " above expected " + expected);
        }
        if (shipments == null) {
            throw SpiException.invalidRequest(SupplyReasons.MODEL_INVALID, "cj order has no shipmentOrderId");
        }
        ObjectNode body = CjCodec.object().put("shipmentOrderId", shipments);
        String payId = ref.attributes().get("payId");
        if (payId != null) {
            body.put("payId", payId);
        }
        CjHttp.CjResponse r;
        try {
            r = s.post("payBalanceV2", "shopping/pay/payBalanceV2", body, 0, true);
        } catch (SpiException e) {
            if (e.kind() != SpiException.Kind.UNKNOWN_OUTCOME) {
                throw e;
            }
            return recheck(ctx, ref, amount, shipments, e);
        }
        if (r.code() == CjErrors.BALANCE_INSUFFICIENT) {
            return new PaymentOutcome(PaymentOutcome.Result.INSUFFICIENT_FUNDS, amount, "");
        }
        if (!r.ok()) {
            SpiException e = r.error("payBalanceV2", true);
            if (e.kind() == SpiException.Kind.UNKNOWN_OUTCOME) {
                return recheck(ctx, ref, amount, shipments, e);
            }
            throw e;
        }
        return paid(amount, shipments, ref);
    }

    private PaymentOutcome recheck(
            CallContext ctx, SupplierOrderRef ref, Money amount, String shipments, SpiException e) {
        try {
            JsonNode o =
                    CjOrders.detail(http.session(ctx), ref.supplierOrderId()).orElse(null);
            if (o != null && CjStatusMapping.paid(CjOrders.status(o))) {
                return paid(amount, shipments, ref);
            }
        } catch (SpiException ignored) {
            // 查不到就保持结果未知
        }
        throw e;
    }

    private static PaymentOutcome paid(Money amount, String shipments, SupplierOrderRef ref) {
        return new PaymentOutcome(
                PaymentOutcome.Result.PAID, amount, shipments == null ? ref.supplierOrderId() : shipments);
    }

    @Override
    public WalletBalance balance(CallContext ctx) {
        CjHttp.Session s = http.session(ctx);
        JsonNode d = s.require(s.get("getBalance", "shopping/pay/getBalance", null, 0, false), "getBalance", false);
        return new WalletBalance(
                CjCodec.usdOrZero(d, "amount"), CjCodec.usdOrZero(d, "freezeAmount"), Instant.now(ctx.clock()));
    }
}
