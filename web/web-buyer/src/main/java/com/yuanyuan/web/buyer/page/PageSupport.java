package com.yuanyuan.web.buyer.page;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.product.api.ExtAttrOption;
import com.yuanyuan.trade.api.ActionPermission;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/** 组件组装的公共方法：金额与数量以字符串输出、组件 hash（data 与 actions 的摘要）、把交易的 ActionPermission 挂成 ComponentAction。 */
public final class PageSupport {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * 组件 id 前缀（专题“结算页与购物车组件化协议”§5.2）：前端按 id 定位组件、消息按 componentId 挂到组件上，
     * 前缀是前后端约定的一部分，只在这里定义。
     */
    public static final String LINE = "line:";

    public static final String GROUP = "group:";
    public static final String SHOP = "shop:";
    public static final String SHIPPING = "shipping:";
    public static final String NOTE = "note:";

    private PageSupport() {}

    public static String lineId(String lineKey) {
        return LINE + lineKey;
    }

    public static String groupId(String groupKey) {
        return GROUP + groupKey;
    }

    public static String shopId(long sellerId) {
        return SHOP + sellerId;
    }

    public static String shippingId(String groupKey) {
        return SHIPPING + groupKey;
    }

    public static String noteId(String groupKey) {
        return NOTE + groupKey;
    }

    /** 行内属性编辑器的选项，与商品页 attrChoices 同形（code、label、required、values[value、label]）。 */
    public static List<Map<String, Object>> attrOptions(List<ExtAttrOption> options) {
        if (options == null) {
            return List.of();
        }
        return options.stream()
                .map(o -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("code", o.code());
                    m.put("label", o.label());
                    m.put("required", o.required());
                    m.put(
                            "values",
                            o.values().stream()
                                    .map(v -> Map.of(
                                            "value",
                                            v,
                                            "label",
                                            o.valueLabels() == null
                                                    ? v
                                                    : o.valueLabels().getOrDefault(v, v)))
                                    .toList());
                    return m;
                })
                .toList();
    }

    public static Map<String, Object> money(Money m) {
        if (m == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("amount", m.toPlainString());
        out.put("currency", m.currency().getCurrencyCode());
        return out;
    }

    public static String qty(Quantity q) {
        return q == null ? null : q.toString();
    }

    public static PageView.Component component(
            String id, String type, Map<String, Object> data, List<PageView.ComponentAction> actions) {
        Map<String, Object> forHash = new LinkedHashMap<>();
        forHash.put("data", data);
        forHash.put("actions", actions);
        String hash = Hashes.sha256Hex(JSON.writeValueAsString(forHash)).substring(0, 16);
        return new PageView.Component(id, type, data, actions, hash);
    }

    /** 交易给出的可执行操作 → 组件操作；固定参数为目标键，输入参数按操作类型给出约束。 */
    public static List<PageView.ComponentAction> actions(
            List<ActionPermission> all, String targetKey, String fixedName, String... types) {
        List<PageView.ComponentAction> out = new ArrayList<>();
        for (String type : types) {
            for (ActionPermission p : all) {
                if (!p.actionType().equals(type) || !targetKey.equals(p.targetKey())) {
                    continue;
                }
                Map<String, Object> fixed = new LinkedHashMap<>();
                if (fixedName != null) {
                    fixed.put(fixedName, targetKey);
                }
                Map<String, PageView.ParamSpec> inputs = new LinkedHashMap<>();
                Map<String, Object> c = p.constraints() == null ? Map.of() : p.constraints();
                switch (type) {
                    case "CHANGE_QTY" ->
                        inputs.put(
                                "quantity",
                                new PageView.ParamSpec(
                                        "INT", c.getOrDefault("min", 1), c.get("maxQuantity"), null, true));
                    case "SET_SHIPPING" ->
                        inputs.put(
                                "method", new PageView.ParamSpec("ENUM", null, null, listOf(c.get("options")), true));
                    case "SET_FULFILL_MODE" ->
                        inputs.put("mode", new PageView.ParamSpec("ENUM", null, null, listOf(c.get("options")), true));
                    case "SET_PICKUP_CONTACT" -> {
                        inputs.put("contactName", new PageView.ParamSpec("STRING", null, 32, null, true));
                        inputs.put("contactPhone", new PageView.ParamSpec("STRING", null, 20, null, true));
                    }
                    case "CHANGE_SKU" ->
                        inputs.put("newOfferId", new PageView.ParamSpec("STRING", null, null, null, true));
                    case "SET_ADDRESS" ->
                        inputs.put("addressId", new PageView.ParamSpec("STRING", null, null, null, true));
                    case "APPLY_PROMO_CODE" ->
                        inputs.put("code", new PageView.ParamSpec("STRING", null, 32, null, true));
                    case "SET_COUPON_MODE" ->
                        inputs.put("mode", new PageView.ParamSpec("ENUM", null, null, List.of("AUTO", "NONE"), true));
                    case "SET_FIELD" -> {
                        fixed.clear();
                        fixed.put("path", targetKey);
                        inputs.put(
                                "value",
                                new PageView.ParamSpec(
                                        "BOOL".equals(c.get("valueType")) ? "BOOL" : "STRING",
                                        null,
                                        c.get("maxLength"),
                                        null,
                                        false));
                    }
                    case "SELECT_SHOP", "SELECT_ALL" -> fixed.put("selected", c.getOrDefault("selected", true));
                    default -> {}
                }
                out.add(new PageView.ComponentAction(type, fixed, inputs, p.enabled(), p.reason()));
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> listOf(Object v) {
        return v instanceof List<?> l ? (List<Object>) l : null;
    }
}
