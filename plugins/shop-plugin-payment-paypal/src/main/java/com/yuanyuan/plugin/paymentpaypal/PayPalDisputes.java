package com.yuanyuan.plugin.paymentpaypal;

import com.yuanyuan.plugin.paymentpaypal.PayPalClient.PayPalHttpException;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.payment.DisputeDetails;
import com.yuanyuan.spi.payment.DisputeEvidence;
import com.yuanyuan.spi.payment.DisputesPort;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.node.ObjectNode;

/** PayPal 拒付：查询、提交证据、接受索赔。 */
final class PayPalDisputes implements DisputesPort {

    private final PayPalClient client;

    PayPalDisputes(PayPalClient client) {
        this.client = client;
    }

    @Override
    public DisputeDetails query(CallContext ctx, String channelDisputeId) {
        return PayPalJson.disputeResult(
                client.callOrFail(ctx, "GET", "/v1/customer/disputes/" + channelDisputeId, null, null));
    }

    /**
     * 提交证据（provide-evidence，multipart 的 input 部分）：只发**一条**证据——有承运商与运单号时作 PROOF_OF_FULFILLMENT（带 tracking_info），
     * 否则作 OTHER；其余文本字段拼进这一条的 notes。一次多条时 PayPal 要求每条带 item_id（沙箱 400 ITEM_ID_IS_MANDATORY_FOR_MULTIPLE_EVIDENCES，
     * 2026-12-03 核实），而争议商品没有 item_id，所以不拆条。不传文件。证据可能含收件人姓名与地址：只发给渠道，不写日志。
     */
    @Override
    public DisputeDetails submitEvidence(CallContext ctx, DisputeEvidence cmd) {
        Map<String, String> f = cmd.fields() == null ? Map.of() : cmd.fields();
        ObjectNode input = PayPalJson.JSON.createObjectNode();
        ObjectNode ev = input.putArray("evidences").addObject();
        boolean tracked = f.get("shipping_tracking_number") != null && f.get("shipping_carrier") != null;
        StringBuilder notes = new StringBuilder();
        f.forEach((k, v) -> {
            boolean inTracking = tracked && (k.startsWith("shipping_tracking") || "shipping_carrier".equals(k));
            if (v != null && !v.isBlank() && !inTracking) {
                notes.append(k).append(": ").append(v).append('\n');
            }
        });
        ev.put("evidence_type", tracked ? "PROOF_OF_FULFILLMENT" : "OTHER");
        if (tracked) {
            ObjectNode track =
                    ev.putObject("evidence_info").putArray("tracking_info").addObject();
            track.put("carrier_name", "OTHER");
            track.put("carrier_name_other", f.get("shipping_carrier"));
            track.put("tracking_number", f.get("shipping_tracking_number"));
        }
        if (!notes.isEmpty()) {
            ev.put("notes", notes.length() > 2000 ? notes.substring(0, 2000) : notes.toString());
        }
        String boundary = "----yy" + UUID.randomUUID().toString().replace("-", "");
        String multipart = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"input\"; filename=\"input.json\"\r\n"
                + "Content-Type: application/json\r\n\r\n"
                + input + "\r\n--" + boundary + "--\r\n";
        try {
            client.callMultipart(
                    ctx,
                    "/v1/customer/disputes/" + cmd.channelDisputeId() + "/provide-evidence",
                    multipart,
                    boundary,
                    cmd.idempotencyKey());
        } catch (PayPalHttpException e) {
            throw client.fail("provide-evidence", e);
        }
        return query(ctx, cmd.channelDisputeId());
    }

    /** 接受索赔（POST accept-claim），之后渠道发 CUSTOMER.DISPUTE.RESOLVED（ACCEPTED → lost）。 */
    @Override
    public DisputeDetails accept(CallContext ctx, String channelDisputeId) {
        client.callOrFail(
                ctx,
                "POST",
                "/v1/customer/disputes/" + channelDisputeId + "/accept-claim",
                "{\"note\":\"Accepted by merchant\"}",
                "accept:" + channelDisputeId);
        return query(ctx, channelDisputeId);
    }
}
