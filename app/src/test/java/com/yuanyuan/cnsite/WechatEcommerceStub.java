package com.yuanyuan.cnsite;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 微信支付平台收付通的进程内桩（iteration-5 #1071）：合单、补差、分账与完结、分账回退、按子单退款。记账规则与 wechatpay-mock 的 ecommerce.mjs 一致：
 * 付款后扣 0.6% 手续费并冻结，分账最多三成，分账后退款从商家可用余额出，余额不够返回 NOT_ENOUGH。
 */
final class WechatEcommerceStub {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @FunctionalInterface
    interface Replier {
        void reply(HttpExchange ex, int status, String body) throws IOException;
    }

    static final class Sub {
        String combine;
        String mchid;
        String no;
        long total;
        long maxSubsidy;
        long frozen;
        long shared;
        long subsidy;
        long refunded;
        boolean finished;
    }

    private final Replier replier;
    private final Map<String, Sub> subs = new LinkedHashMap<>();
    private final Map<String, String> states = new ConcurrentHashMap<>();
    private final Map<String, Long> balances = new ConcurrentHashMap<>();
    private final Map<String, String> sharings = new ConcurrentHashMap<>();
    final List<String> uploads = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** 进件：最近一次提交的内容，按申请号。 */
    final Map<String, JsonNode> applyments = new ConcurrentHashMap<>();
    /** 进件查询的应答，按申请号；没设过是审核中。 */
    final Map<String, Map<String, Object>> applymentStates = new ConcurrentHashMap<>();

    private final Map<String, Long> refunds = new ConcurrentHashMap<>();

    WechatEcommerceStub(HttpServer server, Replier replier) {
        this.replier = replier;
        server.createContext("/v3/combine-transactions/", ex -> serve(ex, this::combine));
        server.createContext("/v3/merchant/media/upload", ex -> {
            uploads.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.ISO_8859_1));
            replier.reply(ex, 200, json(Map.of("media_id", "media-" + uploads.size())));
        });
        server.createContext("/v3/ecommerce/", ex -> serve(ex, this::ecommerce));
    }

    void pay(String combineNo) {
        states.put(combineNo, "SUCCESS");
        subsOf(combineNo).forEach(s -> s.frozen = s.total - fee(s.total));
    }

    Sub sub(String no) {
        return subs.get(no);
    }

    long balance(String mchid) {
        return balances.getOrDefault(mchid, 0L);
    }

    void setBalance(String mchid, long fen) {
        balances.put(mchid, fen);
    }

    private static long fee(long fen) {
        return Math.round(fen * 0.006);
    }

    private static final class Refused extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final int status;

        Refused(int status, String code) {
            super(code);
            this.status = status;
        }
    }

    @FunctionalInterface
    private interface Route {
        String on(String method, String path, JsonNode body, Map<String, String> query);
    }

    private synchronized void serve(HttpExchange ex, Route route) throws IOException {
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Map<String, String> query = new LinkedHashMap<>();
        String raw = ex.getRequestURI().getRawQuery();
        if (raw != null) {
            for (String p : raw.split("&")) {
                query.put(p.substring(0, p.indexOf('=')), p.substring(p.indexOf('=') + 1));
            }
        }
        try {
            String out = route.on(
                    ex.getRequestMethod(),
                    ex.getRequestURI().getPath(),
                    JSON.readTree(body.isBlank() ? "{}" : body),
                    query);
            replier.reply(ex, out.isEmpty() ? 204 : 200, out);
        } catch (Refused e) {
            replier.reply(ex, e.status, json(Map.of("code", e.getMessage(), "message", "refused")));
        }
    }

    private String combine(String method, String path, JsonNode b, Map<String, String> query) {
        String prefix = "/v3/combine-transactions/out-trade-no/";
        if (path.startsWith(prefix)) {
            String no = path.substring(prefix.length()).replace("/close", "");
            if (!states.containsKey(no)) {
                throw new Refused(404, "ORDER_NOT_EXIST");
            }
            if ("POST".equals(method)) {
                states.computeIfPresent(no, (k, v) -> "NOTPAY".equals(v) ? "CLOSED" : v);
                return "";
            }
            return json(Map.of(
                    "combine_appid",
                    "wxTESTMP",
                    "combine_mchid",
                    "1900000001",
                    "combine_out_trade_no",
                    no,
                    "sub_orders",
                    subsOf(no).stream().map(s -> view(s, states.get(no))).toList()));
        }
        String no = b.path("combine_out_trade_no").asString();
        states.putIfAbsent(no, "NOTPAY");
        for (JsonNode x : b.path("sub_orders")) {
            Sub s = new Sub();
            s.combine = no;
            s.mchid = x.path("sub_mchid").asString();
            s.no = x.path("out_trade_no").asString();
            s.total = x.path("amount").path("total_amount").asLong();
            s.maxSubsidy = x.path("settle_info").path("subsidy_amount").asLong(0);
            subs.putIfAbsent(s.no, s);
        }
        return json(
                path.endsWith("/native")
                        ? Map.of("code_url", "weixin://wxpay/bizpayurl?pr=" + no)
                        : Map.of("prepay_id", "wx" + no));
    }

    private List<Sub> subsOf(String combineNo) {
        return subs.values().stream().filter(s -> combineNo.equals(s.combine)).toList();
    }

    private static Map<String, Object> view(Sub s, String state) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mchid", "1900000001");
        m.put("sub_mchid", s.mchid);
        m.put("out_trade_no", s.no);
        m.put("trade_state", state);
        if ("SUCCESS".equals(state)) {
            m.put("transaction_id", "T" + s.no);
            m.put("success_time", "2026-12-29T12:00:00+08:00");
        }
        m.put("amount", Map.of("total_amount", s.total, "currency", "CNY"));
        return m;
    }

    private String ecommerce(String method, String path, JsonNode b, Map<String, String> query) {
        if (path.startsWith("/v3/ecommerce/applyments/")) {
            if ("POST".equals(method)) {
                applyments.put(b.path("out_request_no").asString(), b);
                return json(Map.of("applyment_id", 1));
            }
            String no = path.substring(path.lastIndexOf('/') + 1);
            if (!applyments.containsKey(no)) {
                throw new Refused(404, "RESOURCE_NOT_EXISTS");
            }
            return json(applymentStates.getOrDefault(no, Map.of("applyment_state", "AUDITING")));
        }
        if (path.startsWith("/v3/ecommerce/refunds/")) {
            return "GET".equals(method) ? refundView(path.substring(path.lastIndexOf('/') + 1)) : refund(b);
        }
        String sharing = "/v3/ecommerce/profitsharing/";
        if (path.equals("/v3/ecommerce/subsidies/create")) {
            Sub s = byTxn(b);
            long amount = b.path("amount").asLong();
            if (s.subsidy > 0 || amount > s.maxSubsidy) {
                throw new Refused(400, "INVALID_REQUEST");
            }
            s.subsidy = amount;
            s.frozen += amount;
            return json(Map.of("subsidy_id", "S" + s.no, "result", "SUCCESS"));
        }
        if (path.endsWith("/amounts")) {
            return json(Map.of("unsplit_amount", subs.get(path.split("/")[5].substring(1)).frozen));
        }
        if (path.equals(sharing + "orders") && "GET".equals(method)) {
            String found = sharings.get(query.get("out_order_no"));
            if (found == null) {
                throw new Refused(404, "RESOURCE_NOT_EXISTS");
            }
            return found;
        }
        if (path.equals(sharing + "orders")) {
            return share(b);
        }
        if (path.equals(sharing + "finish-order")) {
            Sub s = byTxn(b);
            String no = b.path("out_order_no").asString();
            credit(s.mchid, s.frozen);
            s.frozen = 0;
            s.finished = true;
            sharings.put(no, json(Map.of("out_order_no", no, "order_id", "F" + no, "status", "FINISHED")));
            return json(Map.of("out_order_no", no, "order_id", "F" + no));
        }
        if (path.equals(sharing + "returnorders")) {
            credit(b.path("sub_mchid").asString(), b.path("amount").asLong());
            return json(Map.of("return_no", "R" + b.path("out_return_no").asString(), "result", "SUCCESS"));
        }
        throw new Refused(404, "NOT_FOUND");
    }

    private String share(JsonNode b) {
        Sub s = byTxn(b);
        JsonNode to = b.path("receivers").path(0);
        long amount = to.path("amount").asLong();
        if (s.maxSubsidy > 0 && s.subsidy == 0) {
            throw new Refused(400, "INVALID_REQUEST");
        }
        if (amount > s.frozen) {
            throw new Refused(403, "NOT_ENOUGH");
        }
        if (s.shared + amount > s.total * 3 / 10) {
            throw new Refused(403, "RULE_LIMIT");
        }
        s.frozen -= amount;
        s.shared += amount;
        String no = b.path("out_order_no").asString();
        String out = json(Map.of(
                "out_order_no",
                no,
                "order_id",
                "P" + no,
                "status",
                "FINISHED",
                "receivers",
                List.of(Map.of("amount", amount, "result", "SUCCESS"))));
        sharings.put(no, out);
        return out;
    }

    private String refund(JsonNode b) {
        Sub s = subs.get(b.path("out_trade_no").asString());
        long amount = b.path("amount").path("refund").asLong();
        long net = amount - fee(amount);
        String no = b.path("out_refund_no").asString();
        if (!refunds.containsKey(no)) {
            if (s.finished) {
                if (balance(s.mchid) < net) {
                    throw new Refused(403, "NOT_ENOUGH");
                }
                credit(s.mchid, -net);
            } else {
                s.frozen -= net;
            }
            s.refunded += amount;
            refunds.put(no, amount);
        }
        return json(Map.of("refund_id", "5030" + no, "out_refund_no", no));
    }

    private String refundView(String no) {
        Long amount = refunds.get(no);
        if (amount == null) {
            throw new Refused(404, "RESOURCE_NOT_EXISTS");
        }
        return json(Map.of(
                "refund_id",
                "5030" + no,
                "out_refund_no",
                no,
                "status",
                "SUCCESS",
                "amount",
                Map.of("refund", amount, "payer_refund", amount, "currency", "CNY")));
    }

    private Sub byTxn(JsonNode b) {
        return subs.get(b.path("transaction_id").asString().substring(1));
    }

    private void credit(String mchid, long fen) {
        balances.merge(mchid, fen, Long::sum);
    }

    /** 子单号，按商家排序，断言用。 */
    Map<String, String> subNosByMerchant(String combineNo) {
        return subsOf(combineNo).stream().collect(Collectors.toMap(s -> s.mchid, s -> s.no));
    }

    private static String json(Object o) {
        return JSON.writeValueAsString(o);
    }
}
