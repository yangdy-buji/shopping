package com.yuanyuan.plugin.supplycj;

import com.yuanyuan.spi.tck.tax.TaxStubServer;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Request;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 包测试与 TCK 用的进程内 CJ 桩（以 TCK 的 {@link TaxStubServer} 为底：有线程池，支持断开与延迟应答）。订单状态在内存里，所有路径前缀共享，故障按路径前缀注入：
 * {@code /f/<故障>/api2.0/v1/…}——RATE（429 + 1600200）、SERVER（500）、AUTH（1600001）、QUOTA（1600201）、SUSPENDED（1600014）、
 * AFTER（createOrderV3 建单后延迟 2 秒应答）、BEFORE（createOrderV3 不建单直接断开）。变体 id 以 {@code OOS-} 开头时加购返回缺货拦截，以 {@code BLOCK-}
 * 开头时返回店铺异常拦截（resolve 后放行）。
 */
final class CjStubServer implements AutoCloseable {

    static final String API_KEY = "stub-api-key";
    static final String OPEN_ID = "stub-open-id";
    static final String TOKEN = "stub-token-1";

    final TaxStubServer server = new TaxStubServer();
    final Map<String, ObjectNode> orders = new ConcurrentHashMap<>();
    final Map<String, String> byNumber = new ConcurrentHashMap<>();
    final AtomicInteger seq = new AtomicInteger();
    volatile BigDecimal balance = new BigDecimal("1000.00");
    volatile BigDecimal unitPrice = new BigDecimal("4.50");
    volatile BigDecimal postage = new BigDecimal("3.20");
    volatile String currency = "USD";
    final List<String> webhookSets = new java.util.concurrent.CopyOnWriteArrayList<>();
    final Map<String, ObjectNode> disputes = new ConcurrentHashMap<>();
    /** 旧运单号 → 新运单号（换号）。 */
    final Map<String, String> replacedTracking = new ConcurrentHashMap<>();

    CjStubServer() {
        server.respondWith(this::respond);
    }

    String baseUrl() {
        return server.baseUrl() + "/api2.0/v1";
    }

    String faultBaseUrl(String fault) {
        return server.baseUrl() + "/f/" + fault + "/api2.0/v1";
    }

    List<Request> requests() {
        return server.requests();
    }

    long count(String pathSuffix) {
        return server.requests().stream()
                .filter(r -> r.pathOnly().endsWith(pathSuffix))
                .count();
    }

    @Override
    public void close() {
        server.close();
    }

    // ---------------------------------------------------------------- 应答

    private Response respond(Request r) {
        String path = r.pathOnly();
        String fault = null;
        if (path.startsWith("/f/")) {
            int i = path.indexOf('/', 3);
            fault = path.substring(3, i);
            path = path.substring(i);
        }
        path = path.replaceFirst("^/api2\\.0/v1/", "");
        if (fault != null) {
            switch (fault) {
                case "RATE" -> {
                    return Response.json(429, err(1600200)).withHeader("Retry-After", "2");
                }
                case "SERVER" -> {
                    return Response.json(500, "{\"message\":\"boom\"}");
                }
                case "AUTH" -> {
                    return Response.json(err(1600001));
                }
                case "QUOTA" -> {
                    return Response.json(err(1600201));
                }
                case "SUSPENDED" -> {
                    return Response.json(err(1600014));
                }
                case "BEFORE" -> {
                    if (path.endsWith("createOrderV3")) {
                        return Response.drop();
                    }
                }
                default -> {
                    // AFTER 与其他：在下面处理
                }
            }
        }
        if (path.equals("authentication/getAccessToken")) {
            JsonNode b = CjCodec.parse(r.body());
            if (!API_KEY.equals(CjCodec.text(b, "apiKey"))) {
                return Response.json(err(1600001));
            }
            return ok(CjCodec.object()
                    .put("openId", OPEN_ID)
                    .put("accessToken", TOKEN)
                    .put("accessTokenExpiryDate", "2099-01-01T00:00:00+08:00"));
        }
        if (!TOKEN.equals(r.header("CJ-Access-Token"))) {
            return Response.json(err(1600001));
        }
        Response res = switch (path) {
            case "setting/get" -> ok(CjCodec.object().put("isSandbox", true).put("qpsLimit", 1));
            case "shopping/order/createOrderV3" -> create(CjCodec.parse(r.body()));
            case "shopping/order/addCart" -> addCart(CjCodec.parse(r.body()));
            case "shopping/order/addCartConfirm" -> confirm(CjCodec.parse(r.body()));
            case "shopping/order/saveGenerateParentOrder" -> parent(CjCodec.parse(r.body()));
            case "shopping/order/storeAbnormal/detail" ->
                ok(CjCodec.object()
                        .put("abnormalSubType", "121")
                        .put("nextAction", "PROCEED")
                        .put("detail", "store abnormal"));
            case "shopping/order/storeAbnormal/resolve" -> resolve(CjCodec.parse(r.body()));
            case "shopping/order/getOrderDetail" -> detail(query(r, "orderId"));
            case "shopping/order/getOrderDetailBatch" -> batch(CjCodec.parse(r.body()));
            case "shopping/order/list" -> list(query(r, "orderNumber"));
            case "shopping/order/deleteOrder" -> delete(query(r, "orderId"));
            case "shopping/pay/payBalanceV2" -> pay(CjCodec.parse(r.body()));
            case "shopping/pay/getBalance" ->
                ok(CjCodec.object().put("amount", balance).put("freezeAmount", 0));
            case "wallet/billingHistory" -> billing(query(r, "pageNum"), query(r, "pageSize"));
            case "logistic/freightCalculate" -> freight();
            case "product/listV2" -> listV2();
            case "product/query" -> product(query(r, "pid"));
            case "product/stock/queryByVid" -> stock(query(r, "vid"));
            case "product/getCategory" -> categories();
            case "logistic/trackInfo" -> trackInfo(query(r, "trackNumber"));
            case "logistic/getOrderTrackHistory" -> trackHistory(CjCodec.parse(r.body()));
            case "webhook/set" -> {
                webhookSets.add(r.body());
                yield ok(CjCodec.object().put("result", true));
            }
            case "disputes/disputeConfirmInfo" -> disputeOptions();
            case "disputes/uploadFile" ->
                ok(CjCodec.JSON.getNodeFactory().stringNode("https://evidence.example.test/x.jpg"));
            case "disputes/create" -> disputeCreate(CjCodec.parse(r.body()));
            case "disputes/getDisputeList" -> disputeList(query(r, "orderId"));
            case "disputes/getDisputeDetail" -> disputeDetail(query(r, "disputeId"));
            case "disputes/cancel", "disputes/reply" -> ok(CjCodec.object().put("result", true));
            default -> Response.json(404, err(1600101));
        };
        if ("AFTER".equals(fault) && path.endsWith("createOrderV3")) {
            return res.delayed(Duration.ofSeconds(2));
        }
        return res;
    }

    private static String query(Request r, String name) {
        int q = r.path().indexOf('?');
        if (q < 0) {
            return null;
        }
        for (String kv : r.path().substring(q + 1).split("&")) {
            String[] p = kv.split("=", 2);
            if (p[0].equals(name)) {
                return java.net.URLDecoder.decode(p.length > 1 ? p[1] : "", java.nio.charset.StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    static String err(int code) {
        return "{\"code\":" + code + ",\"result\":false,\"message\":\"stub error " + code + "\",\"data\":null}";
    }

    private static Response ok(JsonNode data) {
        ObjectNode n = CjCodec.object().put("code", 200).put("result", true).put("message", "Success");
        n.set("data", data);
        return Response.json(CjCodec.write(n));
    }

    private synchronized Response create(JsonNode b) {
        String number = CjCodec.text(b, "orderNumber");
        String existing = byNumber.get(number);
        if (existing != null) {
            ObjectNode o = orders.get(existing);
            ObjectNode n =
                    CjCodec.object().put("code", 1603003).put("result", false).put("message", "ORDER_CODE_EXIST");
            n.putObject("data").put("orderId", existing).put("orderStatus", CjCodec.text(o, "orderStatus"));
            return Response.json(CjCodec.write(n));
        }
        String id = "CJ" + (1000 + seq.incrementAndGet());
        ObjectNode o = CjCodec.object()
                .put("orderId", id)
                .put("orderNum", number)
                .put("orderStatus", "CREATED")
                .put("logisticName", CjCodec.text(b, "logisticName"));
        ArrayNode products = o.putArray("productList");
        BigDecimal goods = BigDecimal.ZERO;
        for (JsonNode p : CjCodec.list(b.get("products"))) {
            long qty = CjCodec.longValue(p, "quantity", 1);
            products.addObject()
                    .put("vid", CjCodec.text(p, "vid"))
                    .put("quantity", qty)
                    .put("sellPrice", unitPrice)
                    .put("lineItemId", "L-" + id + "-" + products.size())
                    .put("storeLineItemId", CjCodec.text(p, "storeLineItemId"));
            goods = goods.add(unitPrice.multiply(BigDecimal.valueOf(qty)));
        }
        o.put("productAmount", goods).put("postageAmount", postage).put("orderAmount", goods.add(postage));
        if (!"USD".equals(currency)) {
            o.put("currency", currency);
        }
        orders.put(id, o);
        byNumber.put(number, id);
        return ok(CjCodec.object().put("orderId", id).put("orderNumber", number).put("orderStatus", "CREATED"));
    }

    private synchronized Response addCart(JsonNode b) {
        String id = b.get("cjOrderIdList").get(0).asString();
        ObjectNode o = orders.get(id);
        if (o == null) {
            return Response.json(err(1603100));
        }
        ObjectNode d = CjCodec.object().put("successCount", 1);
        for (JsonNode p : CjCodec.list(o.get("productList"))) {
            String vid = CjCodec.text(p, "vid");
            String code = vid.startsWith("OOS-")
                    ? "OUT_OF_STOCK"
                    : vid.startsWith("BLOCK-") && !o.has("resolved") ? "121" : null;
            if (code != null) {
                d.put("successCount", 0);
                ObjectNode io = d.putArray("interceptOrders").addObject().put("orderCode", id);
                io.putArray("interceptReason")
                        .addObject()
                        .put("interceptReasonCode", code)
                        .put("simpleTip", code.equals("OUT_OF_STOCK") ? "Out of stock" : "Store abnormal");
                return ok(d);
            }
        }
        if ("CREATED".equals(CjCodec.text(o, "orderStatus"))) {
            o.put("orderStatus", "IN_CART");
        }
        d.putArray("addSuccessOrders").add(id);
        return ok(d);
    }

    private synchronized Response confirm(JsonNode b) {
        String id = b.get("cjOrderIdList").get(0).asString();
        ObjectNode o = orders.get(id);
        if (o == null) {
            return Response.json(err(1603100));
        }
        if (!o.has("shipmentOrderId")) {
            o.put("shipmentOrderId", "SH-" + id);
        }
        if ("IN_CART".equals(CjCodec.text(o, "orderStatus"))) {
            o.put("orderStatus", "UNPAID");
        }
        return ok(CjCodec.object()
                .put("shipmentsId", CjCodec.text(o, "shipmentOrderId"))
                .put("result", 0));
    }

    private synchronized ObjectNode byShipments(String shipments) {
        return orders.values().stream()
                .filter(o -> shipments.equals(CjCodec.text(o, "shipmentOrderId")))
                .findFirst()
                .orElse(null);
    }

    private synchronized Response parent(JsonNode b) {
        ObjectNode o = byShipments(CjCodec.text(b, "shipmentOrderId"));
        if (o == null) {
            return Response.json(err(1603100));
        }
        ObjectNode d = CjCodec.object().put("payId", "PAY-" + CjCodec.text(o, "orderId"));
        d.put("orderMoney", CjCodec.decimal(o, "orderAmount"));
        d.putObject("paymentInformation").put("payableAmount", CjCodec.decimal(o, "orderAmount"));
        return ok(d);
    }

    private synchronized Response resolve(JsonNode b) {
        ObjectNode o = orders.get(CjCodec.text(b, "orderId"));
        if (o == null) {
            return Response.json(err(1603100));
        }
        o.put("resolved", true);
        return ok(CjCodec.object().put("result", true));
    }

    private synchronized Response detail(String id) {
        ObjectNode o = id == null ? null : orders.get(id);
        return o == null ? Response.json(err(1603100)) : ok(o);
    }

    private synchronized Response batch(JsonNode b) {
        ArrayNode out = CjCodec.JSON.createArrayNode();
        for (JsonNode id : CjCodec.list(b.get("orderIds"))) {
            ObjectNode o = orders.get(id.asString());
            if (o != null) {
                out.add(o);
            }
        }
        return ok(out);
    }

    private synchronized Response list(String number) {
        ObjectNode d = CjCodec.object();
        ArrayNode list = d.putArray("list");
        String id = number == null ? null : byNumber.get(number);
        if (id != null) {
            list.add(orders.get(id));
        }
        return ok(d);
    }

    private synchronized Response delete(String id) {
        ObjectNode o = id == null ? null : orders.get(id);
        if (o == null) {
            return Response.json(err(1603100));
        }
        String st = CjCodec.text(o, "orderStatus");
        if (!"CREATED".equals(st) && !"IN_CART".equals(st)) {
            return Response.json(err(1603002));
        }
        o.put("orderStatus", "CANCELLED");
        return ok(CjCodec.object().put("orderId", id));
    }

    private synchronized Response pay(JsonNode b) {
        ObjectNode o = byShipments(CjCodec.text(b, "shipmentOrderId"));
        if (o == null) {
            return Response.json(err(1603100));
        }
        if (!"UNPAID".equals(CjCodec.text(o, "orderStatus"))) {
            return ok(CjCodec.object().put("result", true));
        }
        BigDecimal amount = CjCodec.decimal(o, "orderAmount");
        if (balance.compareTo(amount) < 0) {
            return Response.json(err(1604000));
        }
        balance = balance.subtract(amount);
        o.put("orderStatus", "UNSHIPPED").put("subStatus", "PENDING").put("paymentDate", "2026-11-19T10:00:00+08:00");
        return ok(CjCodec.object().put("result", true));
    }

    /** 余额流水（S9）：固定三条（充值、扣款、索赔退款），按 pageNum / pageSize 分页。 */
    private Response billing(String pageNum, String pageSize) {
        int page = pageNum == null ? 1 : Integer.parseInt(pageNum);
        int size = pageSize == null ? 50 : Integer.parseInt(pageSize);
        String at = java.time.Instant.now().minusSeconds(3600).toString();
        String[][] rows = {
            {"TXN-STUB-1", "RECHARGE", "500.00", "", ""},
            {"TXN-STUB-2", "PAY", "-12.24", "CJ-STUB-ORDER", ""},
            {"TXN-STUB-3", "DISPUTE_REFUND", "3.10", "CJ-STUB-ORDER", "DSP-STUB"}
        };
        tools.jackson.databind.node.ArrayNode list = CjCodec.JSON.createArrayNode();
        for (int k = (page - 1) * size; k < Math.min(rows.length, page * size); k++) {
            list.add(CjCodec.object()
                    .put("id", rows[k][0])
                    .put("type", rows[k][1])
                    .put("amount", rows[k][2])
                    .put("createTime", at)
                    .put("orderId", rows[k][3])
                    .put("disputeId", rows[k][4]));
        }
        tools.jackson.databind.node.ObjectNode d = CjCodec.object().put("total", rows.length);
        d.set("list", list);
        return ok(d);
    }

    private Response freight() {
        ArrayNode d = CjCodec.JSON.createArrayNode();
        d.addObject().put("logisticName", "USPS+").put("logisticAging", "2-5").put("logisticPrice", 5.10);
        d.addObject()
                .put("logisticName", "CJPacket Slow")
                .put("logisticAging", "12-20")
                .put("logisticPrice", 2.10);
        d.addObject()
                .put("logisticName", "CJPacket US")
                .put("logisticAging", "3-7")
                .put("logisticPrice", 3.20);
        return ok(d);
    }

    private Response listV2() {
        ObjectNode d = CjCodec.object().put("totalRecords", 7000).put("pageNumber", 1);
        ArrayNode list = d.putArray("content").addObject().putArray("productList");
        list.addObject()
                .put("id", "P-1")
                .put("nameEn", "Lamp")
                .put("sku", "CJLAMP")
                .put("sellPrice", "4.50")
                .put("bigImage", "https://img.example.test/lamp.jpg")
                .put("categoryId", "C-3");
        return ok(d);
    }

    private Response product(String pid) {
        if (!"P-1".equals(pid)) {
            return ok(null);
        }
        ObjectNode d = CjCodec.object()
                .put("pid", "P-1")
                .put("productNameEn", "Lamp")
                .put("productSku", "CJLAMP")
                .put("categoryId", "C-3")
                .put("entryCode", "9405400000")
                .put("productImageSet", "[\"https://img.example.test/a.jpg\",\"https://img.example.test/b.jpg\"]");
        d.putArray("productProEnSet").add("ELECTRONIC");
        d.putArray("variants")
                .addObject()
                .put("vid", "V-1")
                .put("pid", "P-1")
                .put("variantSku", "CJLAMP-W")
                .put("variantKey", "White")
                .put("variantSellPrice", "4.50")
                .put("variantWeight", "350.4")
                .put("variantLength", "200")
                .put("variantWidth", "120")
                .put("variantHeight", "80.6");
        if (!"USD".equals(currency)) {
            d.put("currency", currency);
        }
        return ok(d);
    }

    private Response stock(String vid) {
        ArrayNode d = CjCodec.JSON.createArrayNode();
        d.addObject()
                .put("vid", vid)
                .put("countryCode", "US")
                .put("areaEn", "US West")
                .put("cjInventoryNum", 40)
                .put("factoryInventoryNum", 999);
        d.addObject()
                .put("vid", vid)
                .put("countryCode", "CN")
                .put("areaEn", "China")
                .put("cjInventoryNum", 500);
        return ok(d);
    }

    private Response categories() {
        ArrayNode d = CjCodec.JSON.createArrayNode();
        ObjectNode first = d.addObject().put("categoryFirstId", "C-1").put("categoryFirstName", "Home");
        ObjectNode second = first.putArray("categoryFirstList")
                .addObject()
                .put("categorySecondId", "C-2")
                .put("categorySecondName", "Lighting");
        second.putArray("categorySecondList")
                .addObject()
                .put("categoryId", "C-3")
                .put("categoryName", "Desk lamps");
        return ok(d);
    }

    private Response trackInfo(String number) {
        ArrayNode d = CjCodec.JSON.createArrayNode();
        if (number != null) {
            d.addObject()
                    .put("trackingNumber", number)
                    .put("logisticName", "USPS+")
                    .put("lastMileCarrier", "USPS")
                    .put("trackingStatus", "Delivered")
                    .put("deliveryTime", "2026-11-20T10:00:00+08:00");
        }
        return ok(d);
    }

    private Response trackHistory(JsonNode b) {
        ArrayNode d = CjCodec.JSON.createArrayNode();
        for (JsonNode n : CjCodec.list(b.get("trackNumbers"))) {
            String cur = replacedTracking.getOrDefault(n.asString(), n.asString());
            d.addObject().put("trackNumber", n.asString()).put("currentTrackNumber", cur);
        }
        return ok(d);
    }

    private Response disputeOptions() {
        ObjectNode d = CjCodec.object().put("maxProductPrice", "9.00");
        d.putArray("expectResultOptionList").add("1").add("2");
        d.putArray("disputeReasonList").addObject().put("disputeReasonId", "1").put("reasonName", "Damaged");
        return ok(d);
    }

    private synchronized Response disputeCreate(JsonNode b) {
        String claimNo = CjCodec.text(b, "businessDisputeId");
        for (ObjectNode x : disputes.values()) {
            if (claimNo.equals(CjCodec.text(x, "businessDisputeId"))) {
                return Response.json(err(1607006));
            }
        }
        String id = "D" + (100 + seq.incrementAndGet());
        disputes.put(
                id,
                CjCodec.object()
                        .put("disputeId", id)
                        .put("businessDisputeId", claimNo)
                        .put("orderId", CjCodec.text(b, "orderId"))
                        .put("expectType", CjCodec.text(b, "expectType"))
                        .put("status", "PROCESSING")
                        .put("images", b.path("imageUrl").size()));
        return ok(CjCodec.JSON.getNodeFactory().stringNode(id));
    }

    private Response disputeList(String orderId) {
        ObjectNode d = CjCodec.object();
        ArrayNode list = d.putArray("list");
        disputes.values().stream()
                .filter(x -> orderId == null || orderId.equals(CjCodec.text(x, "orderId")))
                .forEach(list::add);
        return ok(d);
    }

    private Response disputeDetail(String id) {
        ObjectNode x = id == null ? null : disputes.get(id);
        return x == null ? Response.json(err(1005)) : ok(x);
    }

    List<String> orderIds() {
        return new ArrayList<>(orders.keySet());
    }
}
