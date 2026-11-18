package com.yuanyuan.spi.scene;

import com.yuanyuan.bmf.spec.BizExt;
import com.yuanyuan.bmf.spec.BizInstance;
import com.yuanyuan.bmf.trace.Trace;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * 场景包里扩展实现的基类（平台 SPI 计划 R4，变更 platform-spi #262）：实现类继承它、实现 {@code com.yuanyuan.spi} 下的扩展点接口，并用
 * {@link com.yuanyuan.spi.ext.Extension} 声明匹配条件与优先级，在 {@link ScenePlugin} 子类的构造器里列出。
 *
 * <p>选中与顺序不由实现自己决定：运行时加载场景包后读 {@code @Extension}，结合场景的识别规则、业务身份上启用的场景（配置 {@code scenes}）、
 * 扩展点的执行策略算出判定与顺序，经 {@link #bind} 交给这里；没有绑定的实现永远不会被选中。和平台默认实现（运行时的 {@code PlatformExtension}）
 * 同一口径：
 *
 * <ul>
 *   <li><b>匹配</b>（{@link #test}）：只看运行时给的判定（按原请求的 {@code BizContext}），不经 bmf 的 {@code @Scenario}——礼品单靠属性
 *       （{@code attr:}）识别，属性不是场景（变更 platform-spi #251），{@code @Scenario} 表达不了。
 *   <li><b>顺序</b>（{@link #getPriority}、{@link #getCode}）：运行时算好的序号（场景实现排在平台默认实现之前）与排序名。
 *   <li><b>出错是否中断</b>（{@link #interruptOnError}）：失败策略为拒绝或扩展点为「取第一个」时中断；「全部执行」「归并」且失败跳过时继续。
 * </ul>
 * 这些方法都是 {@code final}：包代码不能绕开运行时的判定。
 */
public abstract class SceneExtension extends BizExt {

    /**
     * 运行时算好的选择口径。
     *
     * @param matcher 是否选中（参数是 bmf 沿身份链查找时这一级的请求）
     * @param priority bmf 排序用的序号，小的先执行
     * @param sortName 序号相同时的排序名
     * @param interruptOnError 这个实现失败后是否不再执行后面的实现
     */
    public record Binding(Predicate<BizInstance> matcher, int priority, String sortName, boolean interruptOnError) {
        public Binding {
            Objects.requireNonNull(matcher, "matcher");
            Objects.requireNonNull(sortName, "sortName");
        }
    }

    private volatile Binding binding;

    /** 由运行时在加载场景包时调用（包代码不要调用）；重复绑定以最后一次为准。 */
    public final void bind(Binding binding) {
        this.binding = Objects.requireNonNull(binding, "binding");
    }

    /** 当前绑定；没有绑定时为 {@code null}。 */
    public final Binding binding() {
        return binding;
    }

    @Override
    public final boolean test(BizInstance target) {
        Binding b = binding;
        return b != null && isEnabled() && b.matcher().test(target);
    }

    @Override
    public final Integer getPriority() {
        Binding b = binding;
        return b == null ? Integer.MAX_VALUE : b.priority();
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
        return b == null || b.interruptOnError();
    }
}
