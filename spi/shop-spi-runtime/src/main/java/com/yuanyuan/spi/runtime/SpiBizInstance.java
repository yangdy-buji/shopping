package com.yuanyuan.spi.runtime;

import com.yuanyuan.bmf.spec.BizInstance;
import com.yuanyuan.bmf.spec.BizInstanceId;
import com.yuanyuan.spi.BizContext;
import java.util.Objects;

/**
 * {@link BizContext} 到 bmf {@link BizInstance} 的适配（平台 SPI 计划 R1 步骤 2）：业务身份编码 → bizCode，场景 → scenarios，单据号 → bizInstanceId，
 * 链路 id → traceId。提供方调用另带本次操作的熔断名（{@link #breakerName()}，没有则不经熔断），由 {@code ShopInvocationGuard} 读取。
 */
public final class SpiBizInstance implements BizInstance {

    private final BizContext biz;
    private final BizInstanceId id;
    private final String breakerName;

    private SpiBizInstance(BizContext biz, String breakerName) {
        this.biz = Objects.requireNonNull(biz, "biz");
        this.breakerName = breakerName;
        BizInstanceId instanceId = new BizInstanceId(
                        biz.identity().code(), biz.documentNo() == null ? "" : biz.documentNo())
                .withScenarios(biz.scenes());
        if (biz.traceId() != null) {
            instanceId.withTraceId(biz.traceId());
        }
        this.id = instanceId;
    }

    public static SpiBizInstance of(BizContext biz) {
        return new SpiBizInstance(biz, null);
    }

    /** 带熔断名的提供方调用。 */
    public static SpiBizInstance forOperation(BizContext biz, String breakerName) {
        return new SpiBizInstance(biz, breakerName);
    }

    @Override
    public BizInstanceId getBizInstanceId() {
        return id;
    }

    public BizContext biz() {
        return biz;
    }

    /** 本次操作经过的熔断名；{@code null} 表示不经熔断。 */
    public String breakerName() {
        return breakerName;
    }

    @Override
    public String toString() {
        return "SpiBizInstance[" + id.getBizCode() + ", scenes=" + id.getScenarios() + "]";
    }
}
