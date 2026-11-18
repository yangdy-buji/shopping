package com.yuanyuan.spi;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 每次 SPI 调用必传的业务上下文（不用线程变量隐式传递）。拿不到业务身份的调用点按缺陷处理，不默认成根身份。
 *
 * <p>业务扩展的匹配条件（{@code com.yuanyuan.spi.ext.ExtensionMatch}）读场景与属性（平台 SPI 计划 R3：原 {@code TagContext} 并入这里，
 * 由 {@code com.yuanyuan.spi.ext.ExtFacts} 组装）：场景是不带个人信息的特征（{@code tag:<标签>}、{@code denied:<能力>}、
 * {@code fulfillment:<履约类型>}、{@code seller:<商家>}），会进 bmf 的选择键与日志；属性是标签与扩展属性的取值（可能是买家填的自由文本，如礼品留言），
 * 只用于匹配，不进日志（{@link #toString()} 只打属性名）。
 *
 * @param identity 业务身份
 * @param scenes 本次处理命中的场景，如 {@code fulfillment:CREDENTIAL}；一次调用可以同时命中多个
 * @param documentNo 单据号（订单号、采购单号等），非单据场景为 {@code null}
 * @param traceId 链路 id，没有为 {@code null}
 * @param attributes 属性名 → 本次处理里出现过的取值（多行时可能多个；只有属性名没有值时为空集合）
 */
public record BizContext(
        BizIdentity identity,
        Set<String> scenes,
        String documentNo,
        String traceId,
        Map<String, Set<String>> attributes) {

    public BizContext {
        Objects.requireNonNull(identity, "identity");
        scenes = scenes == null ? Set.of() : Set.copyOf(scenes);
        if (attributes == null || attributes.isEmpty()) {
            attributes = Map.of();
        } else {
            Map<String, Set<String>> copy = new LinkedHashMap<>();
            attributes.forEach((k, v) -> copy.put(k, v == null ? Set.of() : Set.copyOf(v)));
            attributes = Map.copyOf(copy);
        }
    }

    /** 没有属性的上下文（提供方调用与只按场景匹配的扩展）。 */
    public BizContext(BizIdentity identity, Set<String> scenes, String documentNo, String traceId) {
        this(identity, scenes, documentNo, traceId, Map.of());
    }

    public static BizContext of(BizIdentity identity) {
        return new BizContext(identity, Set.of(), null, null);
    }

    public static BizContext of(String identityCode) {
        return of(BizIdentity.of(identityCode));
    }

    public boolean hasScene(String scene) {
        return scenes.contains(scene);
    }

    /** 有这个属性（不论取值）。 */
    public boolean hasAttribute(String code) {
        return attributes.containsKey(code);
    }

    /** 这个属性出现过这个取值。 */
    public boolean hasAttribute(String code, String value) {
        return attributes.getOrDefault(code, Set.of()).contains(value);
    }

    /** 这个属性出现过的取值；没有时为空集合。 */
    public Set<String> attribute(String code) {
        return attributes.getOrDefault(code, Set.of());
    }

    public BizContext withScene(String scene) {
        Objects.requireNonNull(scene, "scene");
        Set<String> next = new HashSet<>(scenes);
        next.add(scene);
        return new BizContext(identity, next, documentNo, traceId, attributes);
    }

    public BizContext withDocumentNo(String no) {
        return new BizContext(identity, scenes, no, traceId, attributes);
    }

    public BizContext withTraceId(String id) {
        return new BizContext(identity, scenes, documentNo, id, attributes);
    }

    public Optional<String> document() {
        return Optional.ofNullable(documentNo);
    }

    public Optional<String> trace() {
        return Optional.ofNullable(traceId);
    }

    /** 不打属性的取值（可能含个人信息）。 */
    @Override
    public String toString() {
        return "BizContext[identity=" + identity.code() + ", scenes=" + scenes + ", documentNo=" + documentNo
                + ", traceId=" + traceId + ", attributes=" + attributes.keySet() + "]";
    }
}
