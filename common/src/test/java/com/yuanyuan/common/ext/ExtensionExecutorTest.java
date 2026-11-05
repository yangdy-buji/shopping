package com.yuanyuan.common.ext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ExtensionExecutorTest {

    @ExtensionPointSpec(policy = ExecutionPolicy.FIRST_MATCH, onFailure = FailureMode.SKIP)
    interface Pick extends ExtensionPoint {
        String pick();
    }

    @ExtensionPointSpec(policy = ExecutionPolicy.ALL, onFailure = FailureMode.REJECT)
    interface Check extends ExtensionPoint {
        String check();
    }

    @ExtensionPointSpec(policy = ExecutionPolicy.REDUCE, onFailure = FailureMode.SKIP)
    interface Decorate extends ExtensionPoint {
        String decorate(String in);
    }

    interface NoSpec extends ExtensionPoint {}

    @Extension(point = Pick.class, match = "*", priority = 1000)
    static class DefaultPick implements Pick {
        @Override
        public String pick() {
            return "default";
        }
    }

    @Extension(point = Pick.class, match = "tag:plat.oversize", priority = 10)
    static class OversizePick implements Pick {
        @Override
        public String pick() {
            return "oversize";
        }
    }

    @Extension(point = Pick.class, match = "tag:plat.lithium_battery", priority = 10)
    static class LithiumPick implements Pick {
        @Override
        public String pick() {
            return "lithium";
        }
    }

    @Extension(point = Pick.class, match = "tag:plat.oversize&&seller:7", priority = 5)
    static class SellerOversizeFirst implements Pick {
        @Override
        public String pick() {
            return "seller-first";
        }
    }

    @Extension(point = Pick.class, match = "seller:7", priority = 10)
    static class AaaSellerPick implements Pick {
        @Override
        public String pick() {
            return "seller";
        }
    }

    @Extension(point = Pick.class, match = "tag:plat.oversize", priority = 10)
    static class DuplicatePick implements Pick {
        @Override
        public String pick() {
            return "dup";
        }
    }

    @Extension(point = Pick.class, match = "*", priority = 2000)
    static class SecondDefaultPick implements Pick {
        @Override
        public String pick() {
            return "default2";
        }
    }

    @Extension(point = Pick.class, match = "tag:plat.boom", priority = 1)
    static class BoomPick implements Pick {
        @Override
        public String pick() {
            throw new IllegalStateException("boom");
        }
    }

    @Extension(point = Check.class, match = "tag:plat.oversize", priority = 2)
    static class CheckB implements Check {
        @Override
        public String check() {
            return "b";
        }
    }

    @Extension(point = Check.class, match = "tag:plat.oversize", priority = 1)
    static class CheckA implements Check {
        @Override
        public String check() {
            return "a";
        }
    }

    @Extension(point = Check.class, match = "*", priority = 3)
    static class CheckPass implements Check {
        @Override
        public String check() {
            return null;
        }
    }

    @Extension(point = Check.class, match = "tag:plat.boom")
    static class CheckBoom implements Check {
        @Override
        public String check() {
            throw new IllegalStateException("boom");
        }
    }

    @Extension(point = Decorate.class, match = "*", priority = 1)
    static class DecorateX implements Decorate {
        @Override
        public String decorate(String in) {
            return in + "x";
        }
    }

    @Extension(point = Decorate.class, match = "tag:plat.boom", priority = 2)
    static class DecorateBoom implements Decorate {
        @Override
        public String decorate(String in) {
            throw new IllegalStateException("boom");
        }
    }

    @Extension(point = Decorate.class, match = "*", priority = 3)
    static class DecorateY implements Decorate {
        @Override
        public String decorate(String in) {
            return in + "y";
        }
    }

    static class NoAnnotation implements Pick {
        @Override
        public String pick() {
            return "x";
        }
    }

    @Extension(point = Check.class, match = "*")
    static class WrongPoint implements Pick {
        @Override
        public String pick() {
            return "x";
        }
    }

    @Extension(point = Pick.class, match = "color:red")
    static class BadExpression implements Pick {
        @Override
        public String pick() {
            return "x";
        }
    }

    @Extension(point = NoSpec.class, match = "*")
    static class NoSpecImpl implements NoSpec {}

    private static TagContext tagged(String... codes) {
        Map<String, String> tags = new java.util.HashMap<>();
        for (String c : codes) {
            tags.put(c, "true");
        }
        return TagContext.forLine(tags, Map.of(), 0, 1L, "PHYSICAL");
    }

    @Test
    void firstMatchGoesByPriorityAndFallsBackToDefault() {
        ExtensionExecutor x = ExtensionExecutor.of(new DefaultPick(), new OversizePick(), new LithiumPick());
        assertThat(x.first(Pick.class, tagged("plat.oversize"), Pick::pick)).contains("oversize");
        assertThat(x.first(Pick.class, tagged("plat.other"), Pick::pick)).contains("default");
    }

    @Test
    void firstMatchWithoutImplementationsIsEmpty() {
        ExtensionExecutor x = ExtensionExecutor.of(List.of());
        assertThat(x.first(Pick.class, tagged(), Pick::pick)).isEmpty();
    }

    @Test
    void samePriorityPutsPlatformBeforeSellerScopedRegardlessOfClassName() {
        ExtensionExecutor x = ExtensionExecutor.of(new AaaSellerPick(), new OversizePick());
        TagContext ctx =
                new TagContext(Map.of(), Map.of("l", Map.of("plat.oversize", "true")), Map.of(), Map.of(), 7L, null);
        assertThat(x.first(Pick.class, ctx, Pick::pick)).contains("oversize");
    }

    @Test
    void lowerPriorityNumberWinsEvenWhenSellerScoped() {
        ExtensionExecutor x = ExtensionExecutor.of(new SellerOversizeFirst(), new OversizePick());
        TagContext ctx = new TagContext(Map.of("plat.oversize", "true"), Map.of(), Map.of(), Map.of(), 7L, null);
        assertThat(x.first(Pick.class, ctx, Pick::pick)).contains("seller-first");
    }

    @Test
    void equalPriorityOrderIsDeterministicByClassName() {
        ExtensionExecutor x = ExtensionExecutor.of(new OversizePick(), new LithiumPick());
        // 同时命中：LithiumPick 的类名在前
        assertThat(x.first(Pick.class, tagged("plat.oversize", "plat.lithium_battery"), Pick::pick))
                .contains("lithium");
    }

    @Test
    void allRunsEveryMatchInOrderAndDropsNull() {
        ExtensionExecutor x = ExtensionExecutor.of(new CheckB(), new CheckA(), new CheckPass());
        assertThat(x.all(Check.class, tagged("plat.oversize"), Check::check)).containsExactly("a", "b");
        assertThat(x.all(Check.class, tagged(), Check::check)).isEmpty();
    }

    @Test
    void rejectFailurePropagates() {
        ExtensionExecutor x = ExtensionExecutor.of(new CheckBoom());
        assertThatThrownBy(() -> x.all(Check.class, tagged("plat.boom"), Check::check))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("boom");
    }

    @Test
    void skipFailureGoesToDefaultBehaviour() {
        ExtensionExecutor x = ExtensionExecutor.of(new BoomPick(), new DefaultPick());
        assertThat(x.first(Pick.class, tagged("plat.boom"), Pick::pick)).isEmpty();
    }

    @Test
    void reduceAppliesInOrderAndSkipKeepsPreviousValue() {
        ExtensionExecutor x = ExtensionExecutor.of(new DecorateY(), new DecorateBoom(), new DecorateX());
        assertThat(x.reduce(Decorate.class, tagged("plat.boom"), "s", Decorate::decorate))
                .isEqualTo("sxy");
    }

    @Test
    void callStyleMustMatchDeclaredPolicy() {
        ExtensionExecutor x = ExtensionExecutor.of(new DefaultPick());
        assertThatThrownBy(() -> x.all(Pick.class, tagged(), Pick::pick))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("FIRST_MATCH");
    }

    @Test
    void startupRejectsDuplicateMatchAndPriority() {
        assertThatThrownBy(() -> ExtensionExecutor.of(new OversizePick(), new DuplicatePick()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("duplicate extension");
    }

    @Test
    void startupRejectsTwoDefaultsOnFirstMatch() {
        assertThatThrownBy(() -> ExtensionExecutor.of(new DefaultPick(), new SecondDefaultPick()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("more than one default");
    }

    @Test
    void startupRejectsMissingAnnotationWrongPointBadExpressionAndMissingSpec() {
        assertThatThrownBy(() -> ExtensionExecutor.of(new NoAnnotation()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("without @Extension");
        assertThatThrownBy(() -> ExtensionExecutor.of(new WrongPoint()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("does not implement");
        assertThatThrownBy(() -> ExtensionExecutor.of(new BadExpression()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("color:red");
        assertThatThrownBy(() -> ExtensionExecutor.of(new NoSpecImpl()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("@ExtensionPointSpec");
    }

    @Test
    void matchTerms() {
        TagContext ctx = new TagContext(
                Map.of("plat.gift_order", "true"),
                Map.of("a", Map.of("plat.oversize", "true")),
                Map.of("a", Map.of("plat.packing_slip", "GIFT")),
                Map.of("a", java.util.Set.of(Capability.CARTABLE)),
                1024L,
                "VOUCHER");
        assertThat(ExtensionMatch.parse("*").matches(ctx)).isTrue();
        assertThat(ExtensionMatch.parse("tag:plat.oversize").matches(ctx)).isTrue();
        assertThat(ExtensionMatch.parse("tag:plat.gift_order").matches(ctx)).isTrue();
        assertThat(ExtensionMatch.parse("tag:plat.none").matches(ctx)).isFalse();
        assertThat(ExtensionMatch.parse("attr:plat.packing_slip=GIFT").matches(ctx))
                .isTrue();
        assertThat(ExtensionMatch.parse("attr:plat.packing_slip=STANDARD").matches(ctx))
                .isFalse();
        assertThat(ExtensionMatch.parse("attr:plat.packing_slip").matches(ctx)).isTrue();
        assertThat(ExtensionMatch.parse("attr:plat.gift_order=true").matches(ctx))
                .isTrue();
        assertThat(ExtensionMatch.parse("seller:1024").matches(ctx)).isTrue();
        assertThat(ExtensionMatch.parse("seller:1").matches(ctx)).isFalse();
        assertThat(ExtensionMatch.parse("fulfillment:VOUCHER,CREDENTIAL").matches(ctx))
                .isTrue();
        assertThat(ExtensionMatch.parse("fulfillment:PHYSICAL").matches(ctx)).isFalse();
        assertThat(ExtensionMatch.parse("denied:CARTABLE").matches(ctx)).isTrue();
        assertThat(ExtensionMatch.parse("denied:BUYABLE").matches(ctx)).isFalse();
        assertThat(ExtensionMatch.parse("tag:plat.oversize && seller:1024").matches(ctx))
                .isTrue();
        assertThat(ExtensionMatch.parse("tag:plat.oversize&&seller:1").matches(ctx))
                .isFalse();
    }

    @Test
    void referencedCodesListsTagAndAttrOnly() {
        assertThat(ExtensionMatch.parse("tag:plat.a&&attr:plat.b=X&&seller:1&&denied:CARTABLE&&fulfillment:VOUCHER")
                        .referencedCodes())
                .containsExactly("plat.a", "plat.b");
    }

    @Test
    void invalidTermsAreRejected() {
        for (String bad : List.of("", " ", "tag:", "seller:abc", "denied:FLY", "unknown:x", "tag")) {
            assertThatThrownBy(() -> ExtensionMatch.parse(bad)).isInstanceOf(IllegalArgumentException.class);
        }
    }
}
