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
import com.yuanyuan.spi.supply.WalletStatement;
import com.yuanyuan.spi.supply.WalletTxn;
import com.yuanyuan.spi.supply.WalletTxnType;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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

    /** 每页条数（CJ 上限待沙箱确认）。 */
    static final int STATEMENT_PAGE_SIZE = 50;

    /**
     * 余额流水（契约 1.1 能力 WALLET_STATEMENT，平台 SPI S9，platform-spi #904）：{@code wallet/billingHistory}（startTime / endTime 毫秒、pageNum 从 1、pageSize），游标为下一页页码。
     * 字段按 cj-mock 实现（{@code id}、{@code type}、{@code amount} 带符号、{@code balance}、{@code createTime}、{@code orderId}、{@code disputeId}），
     * **待 CJ 沙箱账号到位后按实际报文核对**。类型：RECHARGE、PAY → ORDER_PAYMENT、REFUND、DISPUTE_REFUND → CLAIM_REFUND、ADJUST → ADJUSTMENT，
     * 其余 OTHER。
     */
    @Override
    public WalletStatement statement(CallContext ctx, Instant from, Instant to, String cursor) {
        CjHttp.Session s = http.session(ctx);
        int page = cursor == null ? 1 : Integer.parseInt(cursor);
        JsonNode d = s.require(
                s.get(
                        "billingHistory",
                        "wallet/billingHistory",
                        CjHttp.query(
                                "startTime", String.valueOf(from.toEpochMilli()),
                                "endTime", String.valueOf(to.toEpochMilli()),
                                "pageNum", String.valueOf(page),
                                "pageSize", String.valueOf(STATEMENT_PAGE_SIZE)),
                        0,
                        false),
                "billingHistory",
                false);
        List<WalletTxn> txns = new ArrayList<>();
        List<JsonNode> rows = CjCodec.list(d == null ? null : d.get("list"));
        for (JsonNode r : rows) {
            String id = CjCodec.text(r, "id");
            Money amount = CjCodec.usd(r, "amount");
            Instant at = CjCodec.instant(CjCodec.text(r, "createTime"));
            if (id == null || amount == null || at == null) {
                continue;
            }
            txns.add(new WalletTxn(
                    id,
                    type(CjCodec.text(r, "type", "")),
                    amount,
                    CjCodec.usd(r, "balance"),
                    at,
                    CjCodec.text(r, "orderId", ""),
                    CjCodec.text(r, "disputeId", "")));
        }
        long total = CjCodec.longValue(d, "total", rows.size());
        boolean more = !rows.isEmpty() && (long) page * STATEMENT_PAGE_SIZE < total;
        return new WalletStatement(txns, more ? String.valueOf(page + 1) : null);
    }

    static WalletTxnType type(String cjType) {
        return switch (cjType.toUpperCase(Locale.ROOT)) {
            case "RECHARGE", "TOP_UP" -> WalletTxnType.RECHARGE;
            case "PAY", "PAYMENT", "ORDER_PAY" -> WalletTxnType.ORDER_PAYMENT;
            case "REFUND", "ORDER_REFUND" -> WalletTxnType.REFUND;
            case "DISPUTE_REFUND", "DISPUTE" -> WalletTxnType.CLAIM_REFUND;
            case "ADJUST", "ADJUSTMENT" -> WalletTxnType.ADJUSTMENT;
            default -> WalletTxnType.OTHER;
        };
    }
}
