package com.yuanyuan.trade.domain;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.config.api.BizIdentityApi;
import com.yuanyuan.config.api.ExtDefinitionView;
import com.yuanyuan.product.api.ExtAttrOption;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.ext.ExtFacts;
import com.yuanyuan.spi.runtime.ext.ExtensionExecutor;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.domain.ext.OversizeSplitRule;
import com.yuanyuan.trade.domain.ext.SplitRule;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 买家选择的扩展属性与订单行快照（专题“模型扩展与打标”§7，变更 iteration-5 #355）。纯函数；加购、结算改参数、提交共用同一套判定：
 * 定义可写（ACTIVE）、适用 CART_ITEM、BUYER 可写、值在该 offer 的可选值内、必选项已选。
 */
public final class LineAttrs {

    private static final ExtensionExecutor STANDARD_SPLIT = ExtensionExecutor.of(new OversizeSplitRule());

    public static final String CART_ITEM = "CART_ITEM";
    public static final String ORDER_ITEM = "ORDER_ITEM";
    public static final String FULFILLMENT = "FULFILLMENT";
    public static final String AFTERSALE = "AFTERSALE";

    private LineAttrs() {}

    /** @param kept 仍有效的买家选择；dropped 定义已不可写而丢弃的 code；missing 必选但没选的 code；invalid 值不在可选范围的 code */
    public record Check(Map<String, String> kept, List<String> dropped, List<String> missing, List<String> invalid) {

        /** 买家还得处理的属性（缺必选或已选值失效）：提交会被拦下，购物车与结算页据此提示并给编辑器（展示与执行同一判定）。 */
        public List<String> unresolved() {
            List<String> out = new ArrayList<>(missing);
            out.addAll(invalid);
            return out;
        }
    }

    public static Check check(Map<String, ExtDefinitionView> defs, OfferSnapshotView o, Map<String, String> attrs) {
        Map<String, String> kept = new TreeMap<>();
        List<String> dropped = new ArrayList<>();
        List<String> invalid = new ArrayList<>();
        List<ExtAttrOption> options = o.extAttrOptions() == null ? List.of() : o.extAttrOptions();
        if (attrs != null) {
            attrs.forEach((code, value) -> {
                ExtDefinitionView d = defs.get(code);
                if (d == null) {
                    invalid.add(code); // 禁止自由文本：未登记的 code 不合法（专题 §4）
                    return;
                }
                if (!d.effective() || (!d.writable() && !d.requiredOnPurchase())) {
                    dropped.add(code);
                    return;
                }
                ExtAttrOption opt = options.stream()
                        .filter(x -> x.code().equals(code))
                        .findFirst()
                        .orElse(null);
                if (!d.appliesTo(CART_ITEM)
                        || !d.writableBy("BUYER")
                        || opt == null
                        || !opt.values().contains(value)) {
                    invalid.add(code);
                    return;
                }
                kept.put(code, value);
            });
        }
        List<String> missing = new ArrayList<>();
        for (ExtAttrOption opt : options) {
            if (opt.required() && !kept.containsKey(opt.code()) && !invalid.contains(opt.code())) {
                missing.add(opt.code());
            }
        }
        return new Check(kept, dropped, missing, invalid);
    }

    /** 加购与改参数：非法或缺必选即拒绝；废弃的直接丢弃。返回规范化后的选择（按 code 排序，attr_key 稳定）。 */
    public static Map<String, String> requireValid(
            Map<String, ExtDefinitionView> defs, OfferSnapshotView o, Map<String, String> attrs) {
        Check c = check(defs, o, attrs);
        if (!c.invalid().isEmpty()) {
            throw new BizException(
                    TradeError.TRADE_EXT_ATTR_INVALID, MessageText.of(TradeError.TRADE_EXT_ATTR_INVALID));
        }
        if (!c.missing().isEmpty()) {
            throw new BizException(
                    TradeError.TRADE_EXT_ATTR_REQUIRED, MessageText.of(TradeError.TRADE_EXT_ATTR_REQUIRED));
        }
        return c.kept();
    }

    /** 换规格：保留新规格同样支持的选择，其余移除（调用方提示）。 */
    public static Map<String, String> retainSupported(
            Map<String, ExtDefinitionView> defs, OfferSnapshotView to, Map<String, String> attrs) {
        return check(defs, to, attrs).kept();
    }

    /** 订单行标签快照：商品生效标签中 kind = TAG 且传到 ORDER_ITEM 的。 */
    public static Map<String, String> tagSnapshot(Map<String, ExtDefinitionView> defs, OfferSnapshotView o) {
        Map<String, String> out = new TreeMap<>();
        if (o == null || o.tags() == null) {
            return out;
        }
        o.tags().forEach((code, value) -> {
            ExtDefinitionView d = defs.get(code);
            if (d != null && d.effective() && "TAG".equals(d.kind()) && d.propagatesTo(ORDER_ITEM)) {
                out.put(code, String.valueOf(value));
            }
        });
        return out;
    }

    /** 订单行属性快照：优先级 买家选择 > offer > product（后两者已在商品快照里合并）；只保留传到 ORDER_ITEM 的定义。 */
    public static Map<String, String> attrSnapshot(
            Map<String, ExtDefinitionView> defs, OfferSnapshotView o, Map<String, String> buyerAttrs) {
        Map<String, String> out = new TreeMap<>();
        if (o != null && o.propagatedAttrs() != null) {
            o.propagatedAttrs().forEach((code, value) -> {
                ExtDefinitionView d = defs.get(code);
                if (d != null && d.effective() && d.propagatesTo(ORDER_ITEM)) {
                    out.put(code, value);
                }
            });
        }
        if (buyerAttrs != null && o != null) {
            out.putAll(check(defs, o, buyerAttrs).kept());
        }
        return out;
    }

    /** 下游读取：订单行快照（标签 + 属性）中定义传到该环节的。 */
    public static Map<String, String> forStage(
            Map<String, ExtDefinitionView> defs, Map<String, String> tags, Map<String, String> attrs, String stage) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map<String, String> source : List.of(tags, attrs)) {
            source.forEach((code, value) -> {
                ExtDefinitionView d = defs.get(code);
                if (d != null && d.propagatesTo(stage)) {
                    out.put(code, value);
                }
            });
        }
        return out;
    }

    /** 买家能看到的属性（订单详情）。 */
    public static Map<String, String> buyerVisible(Map<String, ExtDefinitionView> defs, Map<String, String> attrs) {
        Map<String, String> out = new LinkedHashMap<>();
        attrs.forEach((code, value) -> {
            ExtDefinitionView d = defs.get(code);
            if (d != null && d.buyerVisible()) {
                out.put(code, value);
            }
        });
        return out;
    }

    /** 拆单维度（标准实现集，纯函数入口，单测用）。 */
    public static String splitTag(OfferSnapshotView o) {
        return splitTag(STANDARD_SPLIT, o);
    }

    /** 拆单维度：行上命中的分组规则（SplitRule，多个时按优先级，保证 groupKey 确定）。 */
    public static String splitTag(ExtensionExecutor extensions, OfferSnapshotView o) {
        if (o == null || o.tags() == null) {
            return null;
        }
        return extensions
                .first(SplitRule.class, context(o, Map.of()), SplitRule::dimension)
                .orElse(null);
    }

    /**
     * 这一行的扩展点上下文：offer 生效标签、买家属性、能力位；业务身份按 offer 的商家与履约形态推算（还没有订单，平台 SPI 计划 R3，
     * {@link BizIdentityApi#forExtensions}）。
     */
    public static BizContext context(OfferSnapshotView o, Map<String, String> attrs) {
        Map<String, String> tags = new TreeMap<>();
        if (o.tags() != null) {
            o.tags().forEach((code, value) -> tags.put(code, String.valueOf(value)));
        }
        return ExtFacts.forLine(
                BizIdentityApi.forExtensions(null, o.sellerId(), o.fulfillmentType()),
                tags,
                attrs,
                o.capFlags(),
                o.sellerId(),
                o.fulfillmentType() == null ? null : o.fulfillmentType().name());
    }
}
