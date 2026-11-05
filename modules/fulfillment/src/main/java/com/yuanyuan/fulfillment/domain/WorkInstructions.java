package com.yuanyuan.fulfillment.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 作业指引（PickInstructionExt，专题“模型扩展与打标”§9.3、§10 示例二）：按订单行与订单级的标签 / 扩展属性生成拣货单上的指引。纯函数；无命中返回空列表。
 * 文本进拣货单（PDF 只支持 ASCII），所以是英文，不走资源文件；不含个人信息。
 */
public final class WorkInstructions {

    private static final tools.jackson.databind.json.JsonMapper JSON =
            tools.jackson.databind.json.JsonMapper.builder().build();

    private WorkInstructions() {}

    public static String toJson(List<String> instructions) {
        return JSON.writeValueAsString(instructions);
    }

    public static List<String> fromJson(String json) {
        return json == null || json.isBlank()
                ? List.of()
                : JSON.readValue(json, new tools.jackson.core.type.TypeReference<List<String>>() {});
    }

    public record Line(String title, Map<String, String> attrs) {}

    public static List<String> of(List<Line> lines, Map<String, String> orderAttrs) {
        List<String> out = new ArrayList<>();
        boolean giftOrder = orderAttrs != null && "true".equals(orderAttrs.get("plat.gift_order"));
        if (giftOrder) {
            out.add("GIFT ORDER: gift packing slip, no prices");
        }
        for (Line l : lines) {
            Map<String, String> a = l.attrs() == null ? Map.of() : l.attrs();
            if (!giftOrder && "GIFT".equals(a.get("plat.packing_slip"))) {
                out.add("GIFT SLIP, no prices: " + l.title());
            }
            if (a.containsKey("plat.oversize")) {
                out.add("OVERSIZE, two-person handling: " + l.title());
            }
            if (a.containsKey("plat.lithium_battery")) {
                out.add("LITHIUM BATTERY label required: " + l.title());
            }
        }
        return out;
    }
}
