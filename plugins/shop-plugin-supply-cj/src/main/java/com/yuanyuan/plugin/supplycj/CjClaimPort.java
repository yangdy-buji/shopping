package com.yuanyuan.plugin.supplycj;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.ClaimLine;
import com.yuanyuan.spi.supply.ClaimOptions;
import com.yuanyuan.spi.supply.ClaimPort;
import com.yuanyuan.spi.supply.ClaimRef;
import com.yuanyuan.spi.supply.ClaimRequest;
import com.yuanyuan.spi.supply.ClaimStatus;
import com.yuanyuan.spi.supply.ClaimType;
import com.yuanyuan.spi.supply.ClaimView;
import com.yuanyuan.spi.supply.SupplierOrderRef;
import com.yuanyuan.spi.supply.SupplyReasons;
import java.net.URI;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 索赔（CJ 纠纷，{@code disputes/*}）：可选项 {@code disputeConfirmInfo}；发起 {@code create}（{@code businessDisputeId} = 平台索赔单号，expectType 1 退款 /
 * 2 补发，refundType 1 退到余额；证据先逐个 {@code uploadFile}，每次 20 积分）；查询 {@code getDisputeDetail}；取消 {@code cancel}；回复 {@code reply}。
 * 平台行号经订单详情的 {@code storeLineItemId}（下单时写的平台行号）或变体对到 CJ 的 lineItemId。不支持退货索赔（CLAIM_RETURN 不声明）。
 * 核心侧的提交与跟踪在 S9。
 */
final class CjClaimPort implements ClaimPort {

    private final CjHttp http;

    CjClaimPort(CjHttp http) {
        this.http = http;
    }

    @Override
    public ClaimOptions claimOptions(CallContext ctx, SupplierOrderRef ref, List<ClaimLine> lines) {
        CjHttp.Session s = http.session(ctx);
        ObjectNode body = CjCodec.object().put("orderId", ref.supplierOrderId());
        products(s, ref, lines, body.putArray("productInfoList"));
        JsonNode d = s.require(
                s.post("disputeConfirmInfo", "disputes/disputeConfirmInfo", body, 0, false),
                "disputeConfirmInfo",
                false);
        Set<ClaimType> types = EnumSet.noneOf(ClaimType.class);
        for (JsonNode t : CjCodec.list(d.get("expectResultOptionList"))) {
            String v = t.isValueNode() ? t.asString() : "";
            if ("1".equals(v)) {
                types.add(ClaimType.REFUND);
            } else if ("2".equals(v)) {
                types.add(ClaimType.RESHIP);
            }
        }
        List<String> reasons = new ArrayList<>();
        Map<String, String> attrs = new LinkedHashMap<>();
        for (JsonNode r : CjCodec.list(d.get("disputeReasonList"))) {
            String id = CjCodec.text(r, "disputeReasonId");
            if (id != null) {
                reasons.add(id);
                attrs.put("reason." + id, CjCodec.text(r, "reasonName", ""));
            }
        }
        Money max = CjCodec.usd(d, "maxProductPrice");
        if (max != null) {
            attrs.put("maxRefund", max.amount().toPlainString());
        }
        return new ClaimOptions(types, reasons, null, attrs);
    }

    @Override
    public ClaimView createClaim(CallContext ctx, ClaimRequest req) {
        if (req.type() == ClaimType.RETURN) {
            throw SpiException.unsupported("createClaim(RETURN)");
        }
        CjHttp.Session s = http.session(ctx);
        Optional<ClaimView> existing = find(s, req.claimNo(), req.order());
        if (existing.isPresent()) {
            return existing.get();
        }
        ArrayNode images = CjCodec.JSON.createArrayNode();
        for (URI evidence : req.evidence()) {
            JsonNode up = s.require(
                    s.post(
                            "uploadFile",
                            "disputes/uploadFile",
                            CjCodec.object().put("fileUrl", evidence.toString()),
                            20,
                            true),
                    "uploadFile",
                    true);
            String url = up == null ? null : (up.isValueNode() ? up.asString() : CjCodec.text(up, "url"));
            if (url != null) {
                images.add(url);
            }
        }
        ObjectNode body = CjCodec.object()
                .put("businessDisputeId", req.claimNo())
                .put("orderId", req.order().supplierOrderId())
                .put("disputeReasonId", req.reasonCode())
                .put("expectType", req.type() == ClaimType.REFUND ? 1 : 2)
                .put("refundType", 1)
                .put("messageText", req.description());
        body.set("imageUrl", images);
        products(s, req.order(), req.lines(), body.putArray("productInfoList"));
        CjHttp.CjResponse r = s.post("disputeCreate", "disputes/create", body, 0, true);
        if (!r.ok()) {
            // 可能是重复提交：按业务单号再找一次
            Optional<ClaimView> again = find(s, req.claimNo(), req.order());
            if (again.isPresent()) {
                return again.get();
            }
            throw r.error("disputeCreate", true);
        }
        JsonNode d = r.data();
        String id = d == null
                ? null
                : (d.isValueNode() ? d.asString() : CjCodec.text(d, "disputeId", CjCodec.text(d, "id")));
        if (id == null) {
            throw SpiException.unknownOutcome("cj dispute create returned no id", null);
        }
        return new ClaimView(
                new ClaimRef(id, req.claimNo()),
                req.type(),
                ClaimStatus.SUBMITTED,
                "CREATED",
                null,
                null,
                null,
                Map.of("orderId", req.order().supplierOrderId()));
    }

    @Override
    public ClaimView getClaim(CallContext ctx, ClaimRef ref) {
        CjHttp.Session s = http.session(ctx);
        JsonNode d = detail(s, ref.claimId());
        return view(d, ref.claimNo());
    }

    @Override
    public void cancelClaim(CallContext ctx, ClaimRef ref) {
        CjHttp.Session s = http.session(ctx);
        JsonNode d = detail(s, ref.claimId());
        ObjectNode body =
                CjCodec.object().put("disputeId", ref.claimId()).put("orderId", CjCodec.text(d, "orderId", ""));
        s.require(s.post("disputeCancel", "disputes/cancel", body, 0, true), "disputeCancel", true);
    }

    @Override
    public void reply(CallContext ctx, ClaimRef ref, String message, List<URI> evidence) {
        CjHttp.Session s = http.session(ctx);
        ObjectNode body = CjCodec.object().put("disputeId", ref.claimId()).put("messageText", message);
        ArrayNode images = body.putArray("imageUrl");
        for (URI e : evidence) {
            JsonNode up = s.require(
                    s.post(
                            "uploadFile",
                            "disputes/uploadFile",
                            CjCodec.object().put("fileUrl", e.toString()),
                            20,
                            true),
                    "uploadFile",
                    true);
            String url = up == null ? null : (up.isValueNode() ? up.asString() : CjCodec.text(up, "url"));
            if (url != null) {
                images.add(url);
            }
        }
        s.require(s.post("disputeReply", "disputes/reply", body, 0, true), "disputeReply", true);
    }

    private static JsonNode detail(CjHttp.Session s, String disputeId) {
        CjHttp.CjResponse r =
                s.get("getDisputeDetail", "disputes/getDisputeDetail", CjHttp.query("disputeId", disputeId), 0, false);
        JsonNode d = s.require(r, "getDisputeDetail", false);
        if (d == null || d.isNull()) {
            throw SpiException.invalidRequest(SupplyReasons.NOT_FOUND, "cj dispute not found");
        }
        return d;
    }

    private static Optional<ClaimView> find(CjHttp.Session s, String claimNo, SupplierOrderRef order) {
        CjHttp.CjResponse r = s.get(
                "getDisputeList",
                "disputes/getDisputeList",
                CjHttp.query("orderId", order.supplierOrderId(), "pageNum", "1", "pageSize", "50"),
                0,
                false);
        if (!r.ok()) {
            return Optional.empty();
        }
        JsonNode d = r.data();
        JsonNode list = d == null ? null : (d.isArray() ? d : d.get("list"));
        for (JsonNode x : CjCodec.list(list)) {
            if (claimNo.equals(CjCodec.text(x, "businessDisputeId"))) {
                return Optional.of(view(x, claimNo));
            }
        }
        return Optional.empty();
    }

    static ClaimView view(JsonNode d, String claimNo) {
        String raw = CjCodec.text(d, "status", CjCodec.text(d, "disputeStatus", ""));
        ClaimType type = "2".equals(CjCodec.text(d, "expectType")) ? ClaimType.RESHIP : ClaimType.REFUND;
        Money refund = CjCodec.usd(d, "refundAmount");
        String reship = CjCodec.text(d, "reissueOrderId");
        return new ClaimView(
                new ClaimRef(CjCodec.text(d, "disputeId", CjCodec.text(d, "id", "?")), claimNo),
                type,
                status(raw),
                raw,
                refund,
                reship == null ? null : SupplierOrderRef.of(reship, claimNo),
                CjCodec.instant(CjCodec.text(d, "updateDate")),
                Map.of());
    }

    /** DISPUTE 的状态有文字与数字两种写法（供应链页「Webhook 处理」第 5 条），都认；以沙箱实测为准。 */
    static ClaimStatus status(String raw) {
        String s = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
        return switch (s) {
            case "0", "PENDING", "SUBMITTED", "CREATED", "NEW" -> ClaimStatus.SUBMITTED;
            case "2", "APPROVED", "AGREED", "ACCEPTED" -> ClaimStatus.APPROVED;
            case "3", "REJECTED", "REFUSED", "DENIED" -> ClaimStatus.REJECTED;
            case "4", "COMPLETED", "FINISHED", "REFUNDED", "REISSUED", "CLOSED" -> ClaimStatus.COMPLETED;
            case "5", "CANCELLED", "CANCELED" -> ClaimStatus.CANCELLED;
            default -> ClaimStatus.PROCESSING;
        };
    }

    /** 平台行 → CJ 订单行（lineItemId）：先按下单时写的 storeLineItemId（平台行号），再按变体。 */
    private static void products(CjHttp.Session s, SupplierOrderRef ref, List<ClaimLine> lines, ArrayNode out) {
        JsonNode o = CjOrders.detail(s, ref.supplierOrderId())
                .orElseThrow(() -> SpiException.invalidRequest(SupplyReasons.NOT_FOUND, "cj order not found"));
        Map<String, JsonNode> byLine = new HashMap<>();
        Map<String, JsonNode> byVid = new HashMap<>();
        for (JsonNode p : CjCodec.list(o.get("productList"))) {
            String store = CjCodec.text(p, "storeLineItemId");
            if (store != null) {
                byLine.put(store, p);
            }
            String vid = CjCodec.text(p, "vid");
            if (vid != null) {
                byVid.putIfAbsent(vid, p);
            }
        }
        for (ClaimLine l : lines) {
            JsonNode p = byLine.getOrDefault(l.lineNo(), byVid.get(l.sourceVariantId()));
            if (p == null) {
                throw SpiException.invalidRequest(SupplyReasons.NOT_FOUND, "claim line not in cj order");
            }
            ObjectNode x = out.addObject()
                    .put("lineItemId", CjCodec.text(p, "lineItemId", l.lineNo()))
                    .put("quantity", l.quantity());
            String price = CjCodec.text(p, "sellPrice");
            if (price != null) {
                x.put("price", price);
            }
        }
    }
}
