package com.yuanyuan.spi.runtime.ext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.bmf.plugin.BusinessPlugin;
import com.yuanyuan.bmf.spec.BizExt;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.BizIdentity;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.ext.ExecutionPolicy;
import com.yuanyuan.spi.ext.ExtFacts;
import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.ext.ExtensionMatch;
import com.yuanyuan.spi.ext.ExtensionPoint;
import com.yuanyuan.spi.ext.ExtensionPointSpec;
import com.yuanyuan.spi.ext.FailureMode;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.SpiRuntimeConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * R3 新增：扩展点经 SpiInvoker 执行后的超时、执行线程、业务身份条件、业务包优先与 Spring 装配（平台 SPI 计划 R3 验收「超时按失败策略处理」）。
 */
class ExtensionExecutorRuntimeTest {

    private static final BizContext SELF = BizContext.of("self.vsmall.2c");

    @ExtensionPointSpec(policy = ExecutionPolicy.ALL, onFailure = FailureMode.REJECT, timeoutMs = 50)
    interface SlowCheck extends ExtensionPoint {
        String check(long sleepMillis);
    }

    @ExtensionPointSpec(policy = ExecutionPolicy.ALL, onFailure = FailureMode.SKIP, timeoutMs = 50)
    interface SlowNote extends ExtensionPoint {
        String note(long sleepMillis);
    }

    @ExtensionPointSpec(policy = ExecutionPolicy.FIRST_MATCH, onFailure = FailureMode.SKIP, timeoutMs = 50)
    interface SlowPick extends ExtensionPoint {
        String pick(long sleepMillis);
    }

    @ExtensionPointSpec(policy = ExecutionPolicy.REDUCE, onFailure = FailureMode.SKIP, timeoutMs = 50)
    interface SlowDecorate extends ExtensionPoint {
        String decorate(String in, long sleepMillis);
    }

    @ExtensionPointSpec(
            policy = ExecutionPolicy.ALL,
            onFailure = FailureMode.SKIP,
            timeoutMs = 50,
            inTransaction = false)
    interface DetachedNote extends ExtensionPoint {
        String note(long sleepMillis);
    }

    @ExtensionPointSpec(policy = ExecutionPolicy.ALL, onFailure = FailureMode.REJECT)
    interface ThreadProbe extends ExtensionPoint {
        String thread();
    }

    @ExtensionPointSpec(policy = ExecutionPolicy.ALL, onFailure = FailureMode.REJECT, inTransaction = false)
    interface DetachedThreadProbe extends ExtensionPoint {
        String thread();
    }

    @ExtensionPointSpec(policy = ExecutionPolicy.ALL, onFailure = FailureMode.REJECT)
    interface Who extends ExtensionPoint {
        String who();
    }

    @ExtensionPointSpec(policy = ExecutionPolicy.ALL, onFailure = FailureMode.SKIP)
    interface Slip extends ExtensionPoint {
        String slip();
    }

    @Extension(point = Slip.class, match = "attr:plat.packing_slip=GIFT")
    static class GiftSlip extends PlatformExtension implements Slip {
        @Override
        public String slip() {
            return "gift";
        }
    }

    private static String sleepThen(long millis, String value) {
        if (millis > 0) {
            try {
                Thread.sleep(millis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "interrupted";
            }
        }
        return value;
    }

    @Extension(point = SlowCheck.class, match = "*")
    static class SlowCheckImpl extends PlatformExtension implements SlowCheck {
        @Override
        public String check(long sleepMillis) {
            return sleepThen(sleepMillis, "checked");
        }
    }

    @Extension(point = SlowNote.class, match = "*", priority = 1)
    static class SlowNoteFirst extends PlatformExtension implements SlowNote {
        @Override
        public String note(long sleepMillis) {
            return sleepThen(sleepMillis, "slow");
        }
    }

    @Extension(point = SlowNote.class, match = "*", priority = 2)
    static class FastNote extends PlatformExtension implements SlowNote {
        @Override
        public String note(long sleepMillis) {
            return "fast";
        }
    }

    @Extension(point = SlowPick.class, match = "*", priority = 1)
    static class SlowPickFirst extends PlatformExtension implements SlowPick {
        @Override
        public String pick(long sleepMillis) {
            return sleepThen(sleepMillis, "slow");
        }
    }

    @Extension(point = SlowPick.class, match = "tag:plat.oversize", priority = 2)
    static class OtherPick extends PlatformExtension implements SlowPick {
        @Override
        public String pick(long sleepMillis) {
            return "other";
        }
    }

    @Extension(point = SlowDecorate.class, match = "*", priority = 1)
    static class DecorateA extends PlatformExtension implements SlowDecorate {
        @Override
        public String decorate(String in, long sleepMillis) {
            return in + "a";
        }
    }

    @Extension(point = SlowDecorate.class, match = "*", priority = 2)
    static class DecorateSlow extends PlatformExtension implements SlowDecorate {
        @Override
        public String decorate(String in, long sleepMillis) {
            return sleepThen(sleepMillis, in + "SLOW");
        }
    }

    @Extension(point = SlowDecorate.class, match = "*", priority = 3)
    static class DecorateB extends PlatformExtension implements SlowDecorate {
        @Override
        public String decorate(String in, long sleepMillis) {
            return in + "b";
        }
    }

    @Extension(point = DetachedNote.class, match = "*")
    static class DetachedSlow extends PlatformExtension implements DetachedNote {
        @Override
        public String note(long sleepMillis) {
            return sleepThen(sleepMillis, "late");
        }
    }

    @Extension(point = ThreadProbe.class, match = "*")
    static class CallerThreadProbe extends PlatformExtension implements ThreadProbe {
        @Override
        public String thread() {
            return Thread.currentThread().getName();
        }
    }

    @Extension(point = DetachedThreadProbe.class, match = "*")
    static class VirtualThreadProbe extends PlatformExtension implements DetachedThreadProbe {
        @Override
        public String thread() {
            return Thread.currentThread().isVirtual() + ":"
                    + Thread.currentThread().getName();
        }
    }

    @Extension(point = Who.class, match = "biz:s7.vsmall.2c")
    static class SellerSeven extends PlatformExtension implements Who {
        @Override
        public String who() {
            return "s7";
        }
    }

    @Extension(point = Who.class, match = "*", priority = 200)
    static class Anyone extends PlatformExtension implements Who {
        @Override
        public String who() {
            return "anyone";
        }
    }

    private static ExtensionExecutor executor() {
        return ExtensionExecutor.of(
                new SlowCheckImpl(),
                new SlowNoteFirst(),
                new FastNote(),
                new SlowPickFirst(),
                new OtherPick(),
                new DecorateA(),
                new DecorateSlow(),
                new DecorateB(),
                new DetachedSlow(),
                new CallerThreadProbe(),
                new VirtualThreadProbe(),
                new SellerSeven(),
                new Anyone(),
                new GiftSlip());
    }

    /** 属性不在 bmf 的选择缓存键里：场景相同、属性不同的请求必须各自判定（业务扩展的调用器关掉了选择缓存）。 */
    @Test
    void requestsWithTheSameScenesButDifferentAttributesAreMatchedSeparately() {
        ExtensionExecutor x = executor();
        BizIdentity id = BizIdentity.of("self.vsmall.2c");
        for (int i = 0; i < 2; i++) {
            assertThat(x.all(
                            Slip.class,
                            ExtFacts.forLine(id, Map.of(), Map.of("plat.packing_slip", "STANDARD"), 0, 1L, null),
                            Slip::slip))
                    .isEmpty();
            assertThat(x.all(
                            Slip.class,
                            ExtFacts.forLine(id, Map.of(), Map.of("plat.packing_slip", "GIFT"), 0, 1L, null),
                            Slip::slip))
                    .containsExactly("gift");
        }
    }

    @Test
    void timeoutOnARejectPointThrowsUnknownOutcome() {
        ExtensionExecutor x = executor();
        assertThat(x.all(SlowCheck.class, SELF, c -> c.check(0))).containsExactly("checked");
        assertThatThrownBy(() -> x.all(SlowCheck.class, SELF, c -> c.check(200)))
                .isInstanceOf(SpiException.class)
                .satisfies(e -> assertThat(((SpiException) e).kind()).isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME));
    }

    @Test
    void timeoutOnASkipPointSkipsOnlyThatImplementation() {
        ExtensionExecutor x = executor();
        assertThat(x.all(SlowNote.class, SELF, n -> n.note(200))).containsExactly("fast");
        // 取第一个：第一个超时即为空（与失败跳过相同，不往下找）
        BizContext oversize = ExtFacts.forLine(
                BizIdentity.of("self.vsmall.2c"), Map.of("plat.oversize", "true"), Map.of(), 0, 1L, null);
        assertThat(x.first(SlowPick.class, oversize, p -> p.pick(200))).isEmpty();
        assertThat(x.first(SlowPick.class, oversize, p -> p.pick(0))).contains("slow");
        // 归并：超时的一步保留上一步结果
        assertThat(x.reduce(SlowDecorate.class, SELF, "s", (d, in) -> d.decorate(in, 200)))
                .isEqualTo("sab");
        assertThat(x.reduce(SlowDecorate.class, SELF, "s", (d, in) -> d.decorate(in, 0)))
                .isEqualTo("saSLOWb");
    }

    @Test
    void inTransactionPointsRunOnTheCallerThreadOthersOnAVirtualThreadThatIsInterrupted() {
        ExtensionExecutor x = executor();
        assertThat(x.all(ThreadProbe.class, SELF, ThreadProbe::thread))
                .containsExactly(Thread.currentThread().getName());
        assertThat(x.all(DetachedThreadProbe.class, SELF, DetachedThreadProbe::thread))
                .singleElement()
                .satisfies(s -> assertThat(s).startsWith("true:"));
        long start = System.nanoTime();
        assertThat(x.all(DetachedNote.class, SELF, n -> n.note(5_000))).isEmpty();
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(2_000);
    }

    @Test
    void bizTermMatchesTheIdentityAndItsDescendants() {
        ExtensionExecutor x = executor();
        assertThat(x.all(Who.class, BizContext.of("s7.vsmall.2c"), Who::who)).containsExactly("s7", "anyone");
        assertThat(x.all(Who.class, BizContext.of("voucher.s7.vsmall.2c"), Who::who))
                .containsExactly("s7", "anyone");
        assertThat(x.all(Who.class, SELF, Who::who)).containsExactly("anyone");
        assertThat(ExtensionMatch.parse("biz:self.vsmall.2c").matches(BizContext.of("vsmall.2c")))
                .isFalse();
        assertThatThrownBy(() -> ExtensionMatch.parse("biz:Bad Code")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void identitiesOutsideTheRootDoNotReachThePlatformDefaults() {
        assertThat(executor().all(Who.class, BizContext.of("2b"), Who::who)).isEmpty();
    }

    /** 业务包里同一扩展点的实现：挂在子身份上，沿身份链先找到，平台默认实现不再执行（bmf 的「找到即停」）。 */
    public static class SelfWho extends BizExt implements Who {
        @Override
        public String who() {
            return "self-package";
        }
    }

    @Test
    void springWiringRunsBeansThroughTheRuntimeKeepsTheOldMetricAndLetsPackagesOverride(@TempDir Path tmp) {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(SpiRuntimeConfiguration.class))
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .withBean(Anyone.class, Anyone::new)
                .withBean(SellerSeven.class, SellerSeven::new)
                .withBean("selfPackage", BusinessPlugin.class, () -> {
                    BusinessPlugin p = new BusinessPlugin() {};
                    p.withBusinessExtension("self.vsmall.2c", 10, SelfWho.class);
                    p.setName("biz-self");
                    return p;
                })
                .withPropertyValues(
                        "shop.spi.plugins-dir=" + tmp.resolve("none"), "shop.spi.work-dir=" + tmp.resolve("work"))
                .run(ctx -> {
                    ExtensionExecutor x = ctx.getBean(ExtensionExecutor.class);
                    assertThat(x.registeredPoints()).containsExactlyInAnyOrder(Who.class);
                    assertThat(x.all(Who.class, BizContext.of("s7.vsmall.2c"), Who::who))
                            .containsExactly("s7", "anyone");
                    assertThat(x.all(Who.class, BizContext.of("dropship.self.vsmall.2c"), Who::who))
                            .containsExactly("self-package");

                    MeterRegistry meters = ctx.getBean(MeterRegistry.class);
                    assertThat(meters.get("shop.extension.calls")
                                    .tags(
                                            "point",
                                            "Who",
                                            "impl",
                                            "SellerSeven",
                                            "match",
                                            "biz:s7.vsmall.2c",
                                            "outcome",
                                            "hit")
                                    .counter()
                                    .count())
                            .isEqualTo(1.0);
                    assertThat(meters.get("shop.spi.calls")
                                    .tags(
                                            "spi",
                                            "Who",
                                            "plugin",
                                            PlatformDefaultPackage.NAME,
                                            "biz",
                                            "s7.vsmall.2c",
                                            "outcome",
                                            "success")
                                    .counter()
                                    .count())
                            .isEqualTo(2.0);
                    assertThat(ctx.getBean(SpiInvoker.class).packages()).isEmpty();
                });
    }

    @Test
    void implementationsMustExtendPlatformExtension() {
        @Extension(point = Who.class, match = "*")
        class Plain implements Who {
            @Override
            public String who() {
                return "plain";
            }
        }
        assertThatThrownBy(() -> ExtensionExecutor.of(List.of(new Plain())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("must extend");
    }
}
