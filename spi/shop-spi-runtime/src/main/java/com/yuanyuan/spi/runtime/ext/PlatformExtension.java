package com.yuanyuan.spi.runtime.ext;

import com.yuanyuan.bmf.spec.BizExt;
import com.yuanyuan.bmf.spec.BizInstance;
import com.yuanyuan.bmf.trace.Trace;
import com.yuanyuan.spi.ext.ExecutionPolicy;
import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.ext.ExtensionMatch;
import com.yuanyuan.spi.ext.ExtensionPointSpec;
import com.yuanyuan.spi.ext.FailureMode;
import com.yuanyuan.spi.runtime.SpiBizInstance;

/**
 * 平台默认实现的基类（平台 SPI 计划 R3）：平台模块里的扩展实现继承它并实现扩展点接口，用 {@link Extension} 声明匹配条件，注册成 Spring bean，
 * 由 {@link PlatformDefaultPackage} 收进平台默认包、经 bmf 执行器选中执行。它把 {@link Extension} 的声明翻译成 bmf 的选择口径：
 *
 * <ul>
 *   <li><b>匹配</b>（{@link #test}）：按原请求的 {@code BizContext}（身份、场景、属性）判定 {@link ExtensionMatch}；不经 bmf 的 {@code @Scenario}。
 *   <li><b>顺序</b>（{@link #getPriority}、{@link #getCode}）：priority 小的先；相同时平台实现先于带 {@code seller:} 条件的实现；再按类名
 *       （与 R3 之前的执行器相同）。bmf 先按优先级、再按实现名排，所以把「是否带商家条件」并进优先级（{@code priority × 2 + 0/1}）。
 *   <li><b>出错是否中断</b>（{@link #interruptOnError}）：失败策略为拒绝，或策略为取第一个时中断；「全部执行」「归并」且失败跳过时继续执行后面的实现。
 * </ul>
 * 绑定（{@link #bind}）由平台默认包在收集时完成；没有绑定的实现不会被选中。实现的业务逻辑不感知这些。
 *
 * <p>这些方法都是 {@code final}：实现类有 {@code @Transactional} 等注解时 Spring 用 CGLIB 子类代理它，非 final 方法会转给目标对象，而平台默认包收集到并绑定的是代理对象本身；
 * final 方法在代理对象上执行，读到的就是绑定在代理上的声明。扩展点方法照常经代理转给目标对象。
 */
public abstract class PlatformExtension extends BizExt {

    private volatile Binding binding;

    record Binding(ExtensionMatch match, int priority, ExtensionPointSpec spec, String sortName) {}

    /** 平台默认包收集时绑定声明（重复绑定同一声明无副作用）。 */
    final void bind(ExtensionMatch match, int priority, ExtensionPointSpec spec, String sortName) {
        this.binding = new Binding(match, priority, spec, sortName);
    }

    final Binding binding() {
        return binding;
    }

    @Override
    public final boolean test(BizInstance target) {
        Binding b = binding;
        return b != null
                && isEnabled()
                && target instanceof SpiBizInstance s
                && b.match().matches(s.biz());
    }

    @Override
    public final Integer getPriority() {
        Binding b = binding;
        if (b == null) {
            return Integer.MAX_VALUE;
        }
        return Math.addExact(Math.multiplyExact(b.priority(), 2), b.match().sellerScoped() ? 1 : 0);
    }

    @Override
    public final String getCode() {
        Binding b = binding;
        return b == null ? getClass().getName() : b.sortName();
    }

    @Override
    public final boolean isVertical() {
        return false;
    }

    @Override
    public final String getScenario() {
        return null;
    }

    @Override
    public final boolean interruptOnError(Trace trace) {
        Binding b = binding;
        return b == null
                || b.spec().onFailure() == FailureMode.REJECT
                || b.spec().policy() == ExecutionPolicy.FIRST_MATCH;
    }
}
