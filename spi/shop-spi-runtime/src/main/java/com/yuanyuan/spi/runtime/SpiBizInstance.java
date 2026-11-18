package com.yuanyuan.spi.runtime;

import com.yuanyuan.bmf.spec.BizCodeHierarchy;
import com.yuanyuan.bmf.spec.BizInstance;
import com.yuanyuan.bmf.spec.BizInstanceId;
import com.yuanyuan.spi.BizContext;
import java.util.Objects;

/**
 * {@link BizContext} 到 bmf {@link BizInstance} 的适配（平台 SPI 计划 R1 步骤 2）：业务身份编码 → bizCode，场景 → scenarios，单据号 → bizInstanceId，
 * 链路 id → traceId。提供方调用另带本次操作的熔断名（{@link #breakerName()}，没有则不经熔断），由 {@code ShopInvocationGuard} 读取。
 *
 * <p>bmf 沿身份链查找时用 {@link #getParent(BizCodeHierarchy)} 求上一级：这里返回的上一级仍带原请求的 {@link #biz()}（身份、场景、属性），只把
 * bizCode 换成父身份，所以挂在父身份上的实现（如根身份 {@code 2c} 上的平台默认包）按原请求的上下文判定匹配条件（平台 SPI 计划 R3）。
 */
public final class SpiBizInstance implements BizInstance {

    private final BizContext biz;
    private final BizInstanceId id;
    private final String breakerName;

    private SpiBizInstance(BizContext biz, String breakerName) {
        this(biz, breakerName, biz.identity().code());
    }

    private SpiBizInstance(BizContext biz, String breakerName, String levelCode) {
        this.biz = Objects.requireNonNull(biz, "biz");
        this.breakerName = breakerName;
        BizInstanceId instanceId = new BizInstanceId(levelCode, biz.documentNo() == null ? "" : biz.documentNo())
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

    /** 上一级身份：bizCode 换成父身份，原请求的上下文不变；已是根时为 {@code null}。 */
    @Override
    public BizInstance getParent(BizCodeHierarchy hierarchy) {
        String parent = hierarchy.parentOf(id.getBizCode());
        return parent == null ? null : new SpiBizInstance(biz, breakerName, parent);
    }

    /** 原请求的业务上下文（沿身份链查找时各级相同）。 */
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
