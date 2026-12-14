package com.yuanyuan.plugin.supplycj;

import com.yuanyuan.common.Money;
import com.yuanyuan.pluginkit.PluginSettings;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.Interception;
import com.yuanyuan.spi.supply.PurchaseLine;
import com.yuanyuan.spi.supply.PurchaseOrderRequest;
import com.yuanyuan.spi.supply.RejectReason;
import com.yuanyuan.spi.supply.RejectReasonCode;
import com.yuanyuan.spi.supply.ShipTo;
import com.yuanyuan.spi.supply.ShippingQuote;
import com.yuanyuan.spi.supply.SubmitOutcome;
import com.yuanyuan.spi.supply.SupplierOrderRef;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 下单四步的断点续传（供应链页「submit 的 checkpoint」，卡 S5 步骤 4、5）。<b>每次 submit 最多发一个改变 CJ 状态的请求</b>，之后返回带新 checkpoint 的
 * {@code InProgress(状态, 0)}，由核心在同一轮里接着续传（核心一轮最多 6 步，#326）：异常不带续传状态，若一次调用里连做多步、后一步失败，前一步的结果就丢了，
 * 下次会从头再建单。
 *
 * <ul>
 *   <li>NEW：没有物流方式时先定（采购单指定的 → 连接参数 {@code logistic-name} → 运费试算里最便宜且最慢天数不超过 {@code max-delivery-days} 的），
 *       然后 {@code createOrderV3}（orderNumber = 采购单号、shopLogisticsType 2、fromCountryCode = 采购单发货国或 US）；返回「订单已存在」
 *       （{@code 1603003} / ORDER_CODE_EXIST）时进 ECHO；读超时 UNKNOWN_OUTCOME（核心先反查，#327）
 *   <li>ECHO：查回显订单（没给 id 时按单号查列表）：CREATED / IN_CART 从对应 checkpoint 继续，UNPAID 从 CONFIRMED（详情里的 shipmentOrderId），
 *       已付款进 PARENT_READY（下一步给受理），已取消 / 关闭 → {@code Rejected(OTHER, ORDER_CODE_EXIST_CANCELLED)}（待定 S5-3，核心换源，换源单号自然避开）
 *   <li>CREATED → {@code addCart}；IN_CART → {@code addCartConfirm}（没有 shipmentsId 视为拦截）；CONFIRMED → {@code saveGenerateParentOrder} →
 *       {@code AwaitingPayment}（应付 payableAmount / orderMoney）
 *   <li>拦截：缺货类原因（码在 {@code out-of-stock-codes} 或提示含 stock）尽力删除 CJ 订单后 {@code Rejected(OUT_OF_STOCK)}，核心换源；其余
 *       {@code NeedsAction}（带 CJ 原因码与 {@code storeAbnormal/detail} 摘要）进 INTERCEPTED。平台工单「重试」把采购单送回提交中、带原状态（#340），
 *       这里调 {@code storeAbnormal/resolve(PROCEED)} 后回到 resumeCp 继续；「换源 / 关闭」时核心调 {@code cancel} 删除 CJ 订单（待定 S5-4：不用要求
 *       60 秒超时且同账号串行的 proceedFromCart）
 *   <li>PARENT_READY：查订单详情：未付 → AwaitingPayment；已付 → {@code Accepted}（成本按详情拆分）；已取消 → Rejected(OTHER)
 * </ul>
 */
final class CjSubmitFlow {

    static final Set<String> DEFAULT_OOS_CODES = Set.of("OUT_OF_STOCK", "STOCK_SHORTAGE", "INVENTORY_SHORTAGE");

    private final CjQuotePort quotes;

    CjSubmitFlow(CjQuotePort quotes) {
        this.quotes = quotes;
    }

    SubmitOutcome submit(CjHttp.Session s, PurchaseOrderRequest req, CjState st) {
        return switch (st.cp()) {
            case CjState.NEW -> create(s, req, st);
            case CjState.ECHO -> echo(s, req, st);
            case CjState.CREATED -> addCart(s, req, st);
            case CjState.IN_CART -> confirm(s, req, st);
            case CjState.CONFIRMED -> parent(s, req, st);
            case CjState.PARENT_READY -> afterParent(s, req, st);
            case CjState.INTERCEPTED -> resolve(s, st);
            default -> throw SpiException.invalidRequest("unknown cj checkpoint " + st.cp());
        };
    }

    private static SubmitOutcome next(CjState st) {
        return new SubmitOutcome.InProgress(st.toAdapterState(), Duration.ZERO);
    }

    private static SupplierOrderRef ref(PurchaseOrderRequest req, CjState st) {
        Map<String, String> attrs = new LinkedHashMap<>();
        if (st.shipmentsId() != null) {
            attrs.put("shipmentOrderId", st.shipmentsId());
        }
        if (st.payId() != null) {
            attrs.put("payId", st.payId());
        }
        return new SupplierOrderRef(st.cjOrderId(), req.purchaseOrderNo(), attrs);
    }

    // ---------------------------------------------------------------- NEW

    private SubmitOutcome create(CjHttp.Session s, PurchaseOrderRequest req, CjState st) {
        if (st.logisticName() == null) {
            String chosen = logistic(s, req);
            if (chosen == null) {
                return new SubmitOutcome.Rejected(
                        st.toAdapterState(),
                        new RejectReason(RejectReasonCode.ADDRESS_UNREACHABLE, "NO_LOGISTIC", "no cj logistic option"));
            }
            st = st.withLogistic(chosen);
            if (s.sent() > 0) {
                return next(st);
            }
        }
        CjHttp.CjResponse r = s.post("createOrderV3", "shopping/order/createOrderV3", createBody(s, req, st), 0, true);
        if (!r.ok()) {
            if (r.code() == CjErrors.ORDER_EXIST || r.message().contains("ORDER_CODE_EXIST")) {
                JsonNode d = r.data();
                return next(st.at(CjState.ECHO).withOrder(d == null ? null : CjOrders.orderIdOf(d)));
            }
            throw r.error("createOrderV3", true);
        }
        String id = CjOrders.orderIdOf(r.data());
        if (id == null) {
            throw SpiException.unknownOutcome("cj createOrderV3 returned no order id", null);
        }
        return next(st.at(CjState.CREATED).withOrder(id));
    }

    private String logistic(CjHttp.Session s, PurchaseOrderRequest req) {
        if (req.preferredShippingOption().isPresent()) {
            return req.preferredShippingOption().get();
        }
        Optional<String> configured = PluginSettings.nonBlank(s.ctx, "logistic-name");
        if (configured.isPresent()) {
            return configured.get();
        }
        long maxDays = CjHttp.longSetting(s.ctx, "max-delivery-days", 10);
        ShipTo to = req.shipTo();
        List<ShippingQuote> options =
                quotes.quote(s, from(req), to.country(), to.state(), to.postalCode(), req.lines());
        return options.stream()
                .filter(q -> q.maxDays() <= maxDays)
                .min((a, b) -> a.cost().compareTo(b.cost()))
                .or(() -> options.stream().min((a, b) -> a.cost().compareTo(b.cost())))
                .map(ShippingQuote::optionCode)
                .orElse(null);
    }

    static String from(PurchaseOrderRequest req) {
        return req.shipFromCountry() == null || req.shipFromCountry().isBlank() ? "US" : req.shipFromCountry();
    }

    private static ObjectNode createBody(CjHttp.Session s, PurchaseOrderRequest req, CjState st) {
        ShipTo to = req.shipTo();
        ObjectNode b = CjCodec.object()
                .put("orderNumber", req.purchaseOrderNo())
                .put("shippingCountryCode", to.country())
                .put("shippingCountry", CjCodec.countryName(to.country()))
                .put("shippingProvince", to.state())
                .put("shippingCity", to.city())
                .put("shippingZip", to.postalCode())
                .put("shippingCustomerName", to.name())
                .put("shippingAddress", to.line1())
                .put("shippingAddress2", to.line2())
                .put("shippingPhone", to.phone())
                .put(
                        "email",
                        to.email().isBlank() ? s.ctx.setting("relay-email").orElse("") : to.email())
                .put("logisticName", st.logisticName())
                .put("fromCountryCode", from(req))
                .put("shopLogisticsType", 2)
                .put("platform", "Api");
        if (CjHttp.sandbox(s.ctx)) {
            b.put("isSandbox", 1);
        }
        ArrayNode products = b.putArray("products");
        for (PurchaseLine l : req.lines()) {
            products.addObject()
                    .put("vid", l.sourceVariantId())
                    .put("quantity", l.quantity())
                    .put("storeLineItemId", l.lineNo());
        }
        return b;
    }

    // ---------------------------------------------------------------- ECHO

    private SubmitOutcome echo(CjHttp.Session s, PurchaseOrderRequest req, CjState st) {
        Optional<JsonNode> found = st.cjOrderId() != null
                ? CjOrders.detail(s, st.cjOrderId())
                : CjOrders.byOrderNumber(s, req.purchaseOrderNo());
        if (found.isEmpty()) {
            // 回显的订单查不到（已删除）：从头再建，CJ 若仍报已存在则核心按拒单换源（下一轮 ECHO 仍查不到时）
            throw SpiException.businessRejected(
                    RejectReasonCode.OTHER.name(), "cj says order exists but it cannot be found");
        }
        JsonNode o = found.get();
        String id = CjOrders.orderIdOf(o);
        CjState at = st.withOrder(id);
        String status = CjCodec.upper(CjOrders.status(o));
        if (CjStatusMapping.cancelled(status)) {
            return new SubmitOutcome.Rejected(
                    at.toAdapterState(),
                    new RejectReason(
                            RejectReasonCode.OTHER, "ORDER_CODE_EXIST_CANCELLED", "echoed cj order " + status));
        }
        if (CjStatusMapping.paid(status)) {
            return next(at.at(CjState.PARENT_READY));
        }
        return switch (status == null ? "" : status) {
            case "CREATED" -> next(at.at(CjState.CREATED));
            case "UNPAID" -> {
                String shipments = CjCodec.text(o, "shipmentOrderId");
                yield shipments == null
                        ? next(at.at(CjState.IN_CART))
                        : next(at.at(CjState.CONFIRMED).withShipments(shipments));
            }
            default -> next(at.at(CjState.IN_CART));
        };
    }

    // ---------------------------------------------------------------- 加购、确认、父单

    private SubmitOutcome addCart(CjHttp.Session s, PurchaseOrderRequest req, CjState st) {
        CjHttp.CjResponse r = s.post("addCart", "shopping/order/addCart", idList(st), 0, true);
        JsonNode d = s.require(r, "addCart", true);
        List<Interception> reasons = interceptions(d, st);
        if (!reasons.isEmpty()) {
            return intercepted(s, req, st, reasons, CjState.CREATED);
        }
        return next(st.at(CjState.IN_CART));
    }

    private SubmitOutcome confirm(CjHttp.Session s, PurchaseOrderRequest req, CjState st) {
        CjHttp.CjResponse r = s.post("addCartConfirm", "shopping/order/addCartConfirm", idList(st), 0, true);
        JsonNode d = s.require(r, "addCartConfirm", true);
        String shipments = CjCodec.text(d, "shipmentsId");
        if (shipments != null) {
            return next(st.at(CjState.CONFIRMED).withShipments(shipments));
        }
        if ("3".equals(CjCodec.text(d, "result"))) {
            // 已经提交过（重放）：回到 ECHO 按详情里的 shipmentOrderId 继续
            return next(st.at(CjState.ECHO));
        }
        List<Interception> reasons = interceptions(d, st);
        if (reasons.isEmpty()) {
            reasons = List.of(new Interception("NO_SHIPMENTS_ID", "addCartConfirm returned no shipmentsId", Map.of()));
        }
        return intercepted(s, req, st, reasons, CjState.IN_CART);
    }

    private SubmitOutcome parent(CjHttp.Session s, PurchaseOrderRequest req, CjState st) {
        ObjectNode body = CjCodec.object().put("shipmentOrderId", st.shipmentsId());
        CjHttp.CjResponse r =
                s.post("saveGenerateParentOrder", "shopping/order/saveGenerateParentOrder", body, 0, true);
        JsonNode d = s.require(r, "saveGenerateParentOrder", true);
        BigDecimal payable = CjOrders.amount(d.path("paymentInformation"), "payableAmount");
        if (payable == null) {
            payable = CjOrders.amount(d, "orderMoney");
        }
        CjState ready = st.at(CjState.PARENT_READY).withParent(CjCodec.text(d, "payId"), payable);
        if (payable == null) {
            return next(ready);
        }
        return new SubmitOutcome.AwaitingPayment(ready.toAdapterState(), ref(req, ready), Money.of(payable, Money.USD));
    }

    private SubmitOutcome afterParent(CjHttp.Session s, PurchaseOrderRequest req, CjState st) {
        JsonNode o = CjOrders.detail(s, st.cjOrderId())
                .orElseThrow(() -> SpiException.invalidRequest(
                        com.yuanyuan.spi.supply.SupplyReasons.NOT_FOUND, "cj order vanished after parent order"));
        String status = CjOrders.status(o);
        if (CjStatusMapping.cancelled(status)) {
            return new SubmitOutcome.Rejected(
                    st.toAdapterState(), new RejectReason(RejectReasonCode.OTHER, CjCodec.upper(status), ""));
        }
        if (CjStatusMapping.paid(status)) {
            return new SubmitOutcome.Accepted(
                    st.toAdapterState(), List.of(ref(req, st)), CjOrders.cost(o, req.lines()));
        }
        BigDecimal payable = st.payable() != null ? st.payable() : CjOrders.amount(o, "orderAmount");
        CjState ready = st;
        if (st.shipmentsId() == null && CjCodec.text(o, "shipmentOrderId") != null) {
            ready = st.withShipments(CjCodec.text(o, "shipmentOrderId"));
        }
        if (payable == null) {
            throw SpiException.invalidRequest(
                    com.yuanyuan.spi.supply.SupplyReasons.MODEL_INVALID, "cj order has no payable amount");
        }
        return new SubmitOutcome.AwaitingPayment(ready.toAdapterState(), ref(req, ready), Money.of(payable, Money.USD));
    }

    // ---------------------------------------------------------------- 拦截

    private SubmitOutcome intercepted(
            CjHttp.Session s, PurchaseOrderRequest req, CjState st, List<Interception> reasons, String resumeCp) {
        Set<String> oosCodes = outOfStockCodes(s);
        Optional<Interception> oos = reasons.stream()
                .filter(i -> oosCodes.contains(i.code().toUpperCase(Locale.ROOT))
                        || i.detail().toLowerCase(Locale.ROOT).contains("stock"))
                .findFirst();
        if (oos.isPresent()) {
            deleteQuietly(s, st.cjOrderId());
            return new SubmitOutcome.Rejected(
                    st.toAdapterState(),
                    new RejectReason(
                            RejectReasonCode.OUT_OF_STOCK,
                            oos.get().code(),
                            oos.get().detail()));
        }
        String abnormal = null;
        List<Interception> out = new ArrayList<>(reasons);
        try {
            CjHttp.CjResponse r = s.post(
                    "storeAbnormalDetail",
                    "shopping/order/storeAbnormal/detail",
                    CjCodec.object().put("orderId", st.cjOrderId()),
                    0,
                    false);
            if (r.ok() && r.data() != null) {
                abnormal = CjCodec.text(r.data(), "abnormalSubType");
                Map<String, String> attrs = new LinkedHashMap<>();
                attrs.put("cjOrderId", st.cjOrderId());
                putIf(attrs, "abnormalSubType", abnormal);
                putIf(attrs, "nextAction", CjCodec.text(r.data(), "nextAction"));
                JsonNode actions = r.data().get("actions");
                if (actions != null && actions.isArray()) {
                    List<String> names = new ArrayList<>();
                    actions.forEach(a -> names.add(a.isValueNode() ? a.asString() : a.toString()));
                    attrs.put("actions", String.join(",", names));
                }
                out.add(new Interception("STORE_ABNORMAL", CjCodec.text(r.data(), "detail", ""), attrs));
            }
        } catch (SpiException e) {
            // 摘要只是帮运营判断：拿不到不影响拦截本身
        }
        return new SubmitOutcome.NeedsAction(st.intercepted(resumeCp, abnormal).toAdapterState(), out);
    }

    private SubmitOutcome resolve(CjHttp.Session s, CjState st) {
        ObjectNode body = CjCodec.object().put("orderId", st.cjOrderId()).put("action", "PROCEED");
        if (st.abnormal() != null) {
            body.put("abnormalSubType", st.abnormal());
        }
        CjHttp.CjResponse r = s.post("storeAbnormalResolve", "shopping/order/storeAbnormal/resolve", body, 0, true);
        s.require(r, "storeAbnormalResolve", true);
        String resume = st.resumeCp() == null ? CjState.IN_CART : st.resumeCp();
        return next(new CjState(
                resume, st.cjOrderId(), st.shipmentsId(), st.payId(), st.payable(), st.logisticName(), null, null));
    }

    static List<Interception> interceptions(JsonNode d, CjState st) {
        List<Interception> out = new ArrayList<>();
        for (JsonNode o : CjCodec.list(d == null ? null : d.get("interceptOrders"))) {
            for (JsonNode reason : CjCodec.list(o.get("interceptReason"))) {
                String code = CjCodec.text(reason, "interceptReasonCode", "INTERCEPTED");
                String tip = CjCodec.text(reason, "simpleTip", CjCodec.text(reason, "completeTip", ""));
                Map<String, String> attrs = new LinkedHashMap<>();
                putIf(attrs, "cjOrderId", st.cjOrderId());
                putIf(attrs, "orderCode", CjCodec.text(o, "orderCode"));
                out.add(new Interception(code, tip, attrs));
            }
        }
        for (JsonNode reason : CjCodec.list(d == null ? null : d.get("interceptOrderReasons"))) {
            out.add(new Interception(
                    CjCodec.text(reason, "code", "INTERCEPTED"), CjCodec.text(reason, "message", ""), Map.of()));
        }
        return out;
    }

    private static Set<String> outOfStockCodes(CjHttp.Session s) {
        return PluginSettings.nonBlank(s.ctx, "out-of-stock-codes")
                .map(v -> Arrays.stream(v.split(","))
                        .map(x -> x.trim().toUpperCase(Locale.ROOT))
                        .filter(x -> !x.isEmpty())
                        .collect(Collectors.toSet()))
                .orElse(DEFAULT_OOS_CODES);
    }

    static void deleteQuietly(CjHttp.Session s, String orderId) {
        if (orderId == null) {
            return;
        }
        try {
            s.delete("deleteOrder", "shopping/order/deleteOrder", CjHttp.query("orderId", orderId), 0, true);
        } catch (SpiException e) {
            // 尽力而为：未付款的订单不付就不会发货
        }
    }

    private static ObjectNode idList(CjState st) {
        ObjectNode b = CjCodec.object();
        b.putArray("cjOrderIdList").add(st.cjOrderId());
        return b;
    }

    private static void putIf(Map<String, String> m, String k, String v) {
        if (v != null) {
            m.put(k, v);
        }
    }
}
