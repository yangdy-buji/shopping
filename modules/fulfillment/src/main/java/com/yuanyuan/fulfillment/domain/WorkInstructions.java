package com.yuanyuan.fulfillment.domain;

import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.BizIdentity;
import com.yuanyuan.spi.ext.ExtFacts;
import com.yuanyuan.spi.ext.fulfillment.PickInstructionExt;
import com.yuanyuan.spi.runtime.ext.ExtensionExecutor;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 作业指引（PickInstructionExt，专题“模型扩展与打标”§9.3、§10 示例二）：按订单行与订单级的标签 / 扩展属性生成拣货单上的指引。纯函数；无命中返回空列表。
 * 礼品单、大件、锂电池的指引由场景包提供（平台 SPI 计划 R4：scenes/shop-scene-gift、-oversize、-lithium，按业务身份配置启用），平台里没有实现。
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

    /**
     * 订单级一轮，再逐行一轮（行内按优先级），保持“礼物订单在前、指引按行聚在一起”的打印顺序。
     *
     * @param identity 履约单的业务身份（平台 SPI 计划 A5）
     */
    public static List<String> of(
            ExtensionExecutor executor, BizIdentity identity, List<Line> lines, Map<String, String> orderAttrs) {
        Map<String, String> entity = orderAttrs == null ? Map.of() : orderAttrs;
        boolean giftOrder = "true".equals(entity.get("plat.gift_order"));
        List<String> out = new ArrayList<>(executor.all(
                PickInstructionExt.class,
                ExtFacts.ofEntity(identity, entity, 0L, null),
                p -> p.instruction(null, giftOrder)));
        for (Line l : lines) {
            Map<String, String> a = l.attrs() == null ? Map.of() : l.attrs();
            // 下游快照里标签与属性合在一张表（LineAttrs.forStage），两边都按它匹配
            BizContext line = ExtFacts.forLine(identity, a, a, 0L, 0L, null);
            out.addAll(executor.all(PickInstructionExt.class, line, p -> p.instruction(l.title(), giftOrder)));
        }
        return out;
    }
}
