package com.yuanyuan.spi;

import java.util.HashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 每次 SPI 调用必传的业务上下文（不用线程变量隐式传递）。拿不到业务身份的调用点按缺陷处理，不默认成根身份。
 *
 * @param identity 业务身份
 * @param scenes 本次处理命中的场景，如 {@code fulfillment:CREDENTIAL}；一次调用可以同时命中多个
 * @param documentNo 单据号（订单号、采购单号等），非单据场景为 {@code null}
 * @param traceId 链路 id，没有为 {@code null}
 */
public record BizContext(BizIdentity identity, Set<String> scenes, String documentNo, String traceId) {

    public BizContext {
        Objects.requireNonNull(identity, "identity");
        scenes = scenes == null ? Set.of() : Set.copyOf(scenes);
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

    public BizContext withScene(String scene) {
        Objects.requireNonNull(scene, "scene");
        Set<String> next = new HashSet<>(scenes);
        next.add(scene);
        return new BizContext(identity, next, documentNo, traceId);
    }

    public BizContext withDocumentNo(String no) {
        return new BizContext(identity, scenes, no, traceId);
    }

    public BizContext withTraceId(String id) {
        return new BizContext(identity, scenes, documentNo, id);
    }

    public Optional<String> document() {
        return Optional.ofNullable(documentNo);
    }

    public Optional<String> trace() {
        return Optional.ofNullable(traceId);
    }
}
