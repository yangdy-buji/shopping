package com.yuanyuan.plugin.paymentwechatpay;

import com.yuanyuan.common.Money;
import com.yuanyuan.pluginkit.PluginSettings;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.PaymentReasons;
import com.yuanyuan.spi.payment.PayoutResult;
import com.yuanyuan.spi.payment.PayoutResult.Outcome;
import com.yuanyuan.spi.payment.SplitRef;
import com.yuanyuan.spi.payment.SplitSettlementPort;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** 平台收付通的补差、分账、完结与分账回退。微信按微信订单号操作，这里先用合单号查出子单的微信订单号。 */
final class WechatEcommerceSplits implements SplitSettlementPort {

    private static final Logger log = LoggerFactory.getLogger(WechatEcommerceSplits.class);

    private static final String SHARING = "/v3/ecommerce/profitsharing/";
    /** 完结用的单号后缀：分账与完结在微信是两张分账单。 */
    private static final String FINISH = "-F";

    private final WechatPayClient client;
    /** 已把平台登记为分账接收方的商户号（本进程内）。 */
    private final Set<String> receiverReady = ConcurrentHashMap.newKeySet();

    WechatEcommerceSplits(WechatPayClient client) {
        this.client = client;
    }

    static JsonNode subOrder(WechatPayClient client, CallContext ctx, SplitRef split) {
        JsonNode combine = WechatEcommercePayments.queryCombine(client, ctx, split.channelPaymentId());
        for (JsonNode sub : combine.path("sub_orders")) {
            if (split.splitNo().equals(sub.path("out_trade_no").asString(""))
                    && split.channelAccountId().equals(sub.path("sub_mchid").asString(""))) {
                if (sub.path("transaction_id").asString("").isBlank()) {
                    throw SpiException.invalidRequest(PaymentReasons.STATE, "wechatpay sub order not paid");
                }
                return sub;
            }
        }
        throw SpiException.invalidRequest(PaymentReasons.TOKEN_INVALID, "wechatpay sub order not found");
    }

    private String transactionId(CallContext ctx, SplitRef split) {
        return subOrder(client, ctx, split).path("transaction_id").asString("");
    }

    @Override
    public Money frozen(CallContext ctx, SplitRef split) {
        JsonNode r = client.json(
                ctx,
                "sharing-amounts",
                "GET",
                SHARING + "orders/" + transactionId(ctx, split) + "/amounts",
                null,
                false);
        return WechatPayMapping.yuan(r.path("unsplit_amount").asLong());
    }

    @Override
    public PayoutResult subsidize(CallContext ctx, SplitRef split, String subsidyNo, Money amount) {
        ObjectNode b = body(split, transactionId(ctx, split));
        b.put("amount", WechatPayMapping.fen(amount));
        b.put("description", "平台补差");
        b.put("out_subsidy_no", WechatPayMapping.outNo(subsidyNo, "out_subsidy_no"));
        Reply r = post(ctx, "subsidy", "/v3/ecommerce/subsidies/create", b);
        if (r.refused() != null) {
            return r.refused();
        }
        String result = r.body().path("result").asString("");
        return "SUCCESS".equals(result)
                ? PayoutResult.done(r.body().path("subsidy_id").asString(subsidyNo))
                : new PayoutResult(Outcome.REJECTED, null, "SUBSIDY_" + result);
    }

    @Override
    public PayoutResult settle(CallContext ctx, SplitRef split, String settleNo, Money platformShare) {
        String no = WechatPayMapping.outNo(settleNo, "out_order_no");
        String txn = transactionId(ctx, split);
        JsonNode finished = find(ctx, split, txn, no + FINISH);
        if (finished != null) {
            return finishState(finished);
        }
        if (platformShare.isPositive()) {
            PayoutResult shared = share(ctx, split, txn, no, platformShare);
            if (shared.outcome() != Outcome.DONE) {
                return shared;
            }
        }
        ObjectNode b = body(split, txn);
        b.put("out_order_no", no + FINISH);
        b.put("description", "分账完成，解冻剩余货款");
        Reply r = post(ctx, "sharing-finish", SHARING + "finish-order", b);
        if (r.refused() != null) {
            // 平台分走的就是全部，没有剩余可解冻
            return "NOT_ENOUGH".equals(r.refused().code()) ? PayoutResult.done(no) : r.refused();
        }
        return new PayoutResult(Outcome.PROCESSING, null, null);
    }

    private PayoutResult share(CallContext ctx, SplitRef split, String txn, String no, Money amount) {
        JsonNode order = find(ctx, split, txn, no);
        if (order == null) {
            ensureReceiver(ctx);
            ObjectNode b = body(split, txn);
            b.put("out_order_no", no);
            b.put("finish", false);
            ObjectNode to = b.putArray("receivers").addObject();
            to.put("type", "MERCHANT_ID");
            to.put("receiver_account", PluginSettings.required(ctx, "mchid", "wechatpay"));
            to.put("amount", WechatPayMapping.fen(amount));
            to.put("description", "平台服务费");
            Reply r = post(ctx, "sharing", SHARING + "orders", b);
            if (r.refused() != null) {
                return r.refused();
            }
            order = r.body();
        }
        JsonNode receiver = order.path("receivers").path(0);
        return switch (receiver.path("result").asString("")) {
            case "SUCCESS" -> PayoutResult.done(order.path("order_id").asString(no));
            case "CLOSED" ->
                new PayoutResult(
                        Outcome.REJECTED, null, receiver.path("fail_reason").asString("CLOSED"));
            default -> new PayoutResult(Outcome.PROCESSING, null, null);
        };
    }

    private static PayoutResult finishState(JsonNode order) {
        return "FINISHED".equals(order.path("status").asString(""))
                ? PayoutResult.done(order.path("order_id").asString(""))
                : new PayoutResult(Outcome.PROCESSING, null, null);
    }

    @Override
    public PayoutResult giveBack(CallContext ctx, SplitRef split, String settleNo, String returnNo, Money amount) {
        ObjectNode b = body(split, transactionId(ctx, split));
        b.put("out_order_no", WechatPayMapping.outNo(settleNo, "out_order_no"));
        b.put("out_return_no", WechatPayMapping.outNo(returnNo, "out_return_no"));
        b.put("return_mchid", PluginSettings.required(ctx, "mchid", "wechatpay"));
        b.put("amount", WechatPayMapping.fen(amount));
        b.put("description", "买家退款，退回平台服务费");
        Reply r = post(ctx, "sharing-return", SHARING + "returnorders", b);
        if (r.refused() != null) {
            return r.refused();
        }
        return switch (r.body().path("result").asString("")) {
            case "SUCCESS" -> PayoutResult.done(r.body().path("return_no").asString(returnNo));
            case "FAILED" ->
                new PayoutResult(
                        Outcome.REJECTED, null, r.body().path("fail_reason").asString("FAILED"));
            default -> new PayoutResult(Outcome.PROCESSING, null, null);
        };
    }

    // ---- 工具 ----

    /** 查分账单（分账与完结共用），没有时返回空。 */
    private JsonNode find(CallContext ctx, SplitRef split, String txn, String outOrderNo) {
        WechatPayClient.Reply r = client.call(
                ctx,
                "GET",
                SHARING + "orders?sub_mchid=" + WechatPayMapping.outNo(split.channelAccountId(), "sub_mchid")
                        + "&transaction_id=" + txn + "&out_order_no=" + outOrderNo,
                null,
                false);
        if (r.status() == 404 || "RESOURCE_NOT_EXISTS".equals(WechatPayClient.errorCode(r))) {
            return null;
        }
        if (r.status() / 100 != 2) {
            throw WechatPayClient.classify("sharing-query", r, false);
        }
        return WechatPayPaymentProvider.JSON.readTree(r.body());
    }

    /** 平台是分账接收方；微信要求先登记。登记失败不拦分账：可能已在商户平台登记过，真没登记时分账会以 NO_RELATION 关闭。 */
    private void ensureReceiver(CallContext ctx) {
        String mchid = PluginSettings.required(ctx, "mchid", "wechatpay");
        String name = PluginSettings.nonBlank(ctx, "merchant-name").orElse(null);
        if (name == null || !receiverReady.add(mchid)) {
            return;
        }
        ObjectNode b = WechatPayPaymentProvider.JSON.createObjectNode();
        b.put("type", "MERCHANT_ID");
        b.put("account", mchid);
        b.put("name", name);
        b.put("relation_type", "PLATFORM");
        try {
            client.json(
                    ctx,
                    "sharing-receiver",
                    "POST",
                    SHARING + "receivers/add",
                    WechatPayPaymentProvider.JSON.writeValueAsString(b),
                    false);
        } catch (SpiException e) {
            receiverReady.remove(mchid);
            log.warn("wechatpay cannot register the platform as a profit sharing receiver: {}", e.getMessage());
        }
    }

    private static ObjectNode body(SplitRef split, String txn) {
        ObjectNode b = WechatPayPaymentProvider.JSON.createObjectNode();
        b.put("sub_mchid", split.channelAccountId());
        b.put("transaction_id", txn);
        return b;
    }

    /** 二选一：渠道明确拒绝，或成功应答。 */
    private record Reply(JsonNode body, PayoutResult refused) {}

    /** 资金类写请求：余额不足与参数、规则拒绝放进返回值；鉴权、限流、5xx 照常抛出，由平台用同一单号重发。 */
    private Reply post(CallContext ctx, String op, String path, ObjectNode body) {
        WechatPayClient.Reply r =
                client.call(ctx, "POST", path, WechatPayPaymentProvider.JSON.writeValueAsString(body), false);
        if (r.status() / 100 == 2) {
            return new Reply(WechatPayPaymentProvider.JSON.readTree(r.body()), null);
        }
        String code = WechatPayClient.errorCode(r);
        if (r.status() == 403 && "NOT_ENOUGH".equals(code)) {
            return new Reply(null, new PayoutResult(Outcome.INSUFFICIENT_BALANCE, null, code));
        }
        if (r.status() == 400 || (r.status() == 403 && "RULE_LIMIT".equals(code))) {
            log.warn("wechatpay {} refused: status={} code={}", op, r.status(), code);
            return new Reply(null, new PayoutResult(Outcome.REJECTED, null, code));
        }
        throw WechatPayClient.classify(op, r, false);
    }
}
