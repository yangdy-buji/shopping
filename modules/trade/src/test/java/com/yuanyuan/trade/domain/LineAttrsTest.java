package com.yuanyuan.trade.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.config.api.ExtDefinitionView;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.SplitGroup;
import com.yuanyuan.product.api.ExtAttrOption;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.scene.oversize.OversizeScene;
import com.yuanyuan.spi.runtime.ext.ExtensionExecutor;
import com.yuanyuan.spi.runtime.ext.ScenePackages;
import com.yuanyuan.spi.runtime.ext.SceneSettings;
import com.yuanyuan.trade.api.TradeError;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class LineAttrsTest {

    /** 大件拆单规则在场景包 scene-oversize 里（平台 SPI 计划 R4），根身份启用。 */
    private static final ExtensionExecutor OVERSIZE = ExtensionExecutor.of(
            List.of(),
            ScenePackages.of(
                    SceneSettings.of(Map.of("2c", List.of("oversize")), Map.of()), List.of(new OversizeScene())));

    static ExtDefinitionView def(String code, String kind, String status, List<String> propagate, boolean visible) {
        return new ExtDefinitionView(
                code,
                "PLATFORM",
                0,
                kind,
                "ENUM",
                List.of(),
                Set.of("OFFER", "CART_ITEM", "ORDER_ITEM"),
                Set.of("OPS", "BUYER"),
                visible,
                true,
                propagate,
                Map.of(),
                false,
                null,
                status,
                1,
                null,
                null,
                0,
                null);
    }

    static final Map<String, ExtDefinitionView> DEFS = Map.of(
            "plat.packing_slip",
                    def(
                            "plat.packing_slip",
                            "ATTRIBUTE",
                            "ACTIVE",
                            List.of("CART_ITEM", "ORDER_ITEM", "FULFILLMENT", "AFTERSALE"),
                            true),
            "plat.old", def("plat.old", "ATTRIBUTE", "DEPRECATED", List.of("ORDER_ITEM"), false),
            "plat.oversize", def("plat.oversize", "TAG", "ACTIVE", List.of("ORDER_ITEM", "FULFILLMENT"), false),
            "plat.no_search", def("plat.no_search", "TAG", "ACTIVE", List.of(), false));

    static OfferSnapshotView offer(List<ExtAttrOption> options, Map<String, Object> tags, Map<String, String> attrs) {
        OfferSnapshotView o = mock(OfferSnapshotView.class);
        when(o.extAttrOptions()).thenReturn(options);
        when(o.tags()).thenReturn(tags);
        when(o.propagatedAttrs()).thenReturn(attrs);
        return o;
    }

    static ExtAttrOption slip(boolean required) {
        return new ExtAttrOption(
                "plat.packing_slip", "Packing slip", List.of("STANDARD", "GIFT"), required, Map.of("GIFT", "Gift"));
    }

    @Test
    void validChoiceKeptAndUnknownValueRejected() {
        OfferSnapshotView o = offer(List.of(slip(false)), Map.of(), Map.of());
        assertThat(LineAttrs.requireValid(DEFS, o, Map.of("plat.packing_slip", "GIFT")))
                .containsEntry("plat.packing_slip", "GIFT");
        assertThatThrownBy(() -> LineAttrs.requireValid(DEFS, o, Map.of("plat.packing_slip", "OTHER")))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(TradeError.TRADE_EXT_ATTR_INVALID));
    }

    @Test
    void offerWithoutOptionRejectsTheChoice() {
        OfferSnapshotView o = offer(List.of(), Map.of(), Map.of());
        assertThatThrownBy(() -> LineAttrs.requireValid(DEFS, o, Map.of("plat.packing_slip", "GIFT")))
                .isInstanceOf(BizException.class);
    }

    @Test
    void requiredMissingIsBlocked() {
        OfferSnapshotView o = offer(List.of(slip(true)), Map.of(), Map.of());
        assertThatThrownBy(() -> LineAttrs.requireValid(DEFS, o, Map.of()))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(TradeError.TRADE_EXT_ATTR_REQUIRED));
        assertThat(LineAttrs.check(DEFS, o, Map.of()).missing()).containsExactly("plat.packing_slip");
    }

    @Test
    void deprecatedOptionalChoiceIsDroppedNotBlocked() {
        OfferSnapshotView o = offer(List.of(), Map.of(), Map.of());
        LineAttrs.Check c = LineAttrs.check(DEFS, o, Map.of("plat.old", "x"));
        assertThat(c.dropped()).containsExactly("plat.old");
        assertThat(c.invalid()).isEmpty();
        assertThat(c.kept()).isEmpty();
    }

    @Test
    void unregisteredCodeIsInvalidNotDropped() {
        OfferSnapshotView o = offer(List.of(), Map.of(), Map.of());
        assertThat(LineAttrs.check(DEFS, o, Map.of("free.text", "x")).invalid()).containsExactly("free.text");
    }

    @Test
    void changeSkuKeepsOnlySupported() {
        assertThat(LineAttrs.retainSupported(
                        DEFS, offer(List.of(), Map.of(), Map.of()), Map.of("plat.packing_slip", "GIFT")))
                .isEmpty();
        assertThat(LineAttrs.retainSupported(
                        DEFS, offer(List.of(slip(false)), Map.of(), Map.of()), Map.of("plat.packing_slip", "GIFT")))
                .containsEntry("plat.packing_slip", "GIFT");
    }

    @Test
    void snapshotKeepsPropagatedAndBuyerWins() {
        OfferSnapshotView o = offer(
                List.of(slip(false)),
                Map.of("plat.oversize", "", "plat.no_search", ""),
                Map.of("plat.packing_slip", "STANDARD"));
        assertThat(LineAttrs.tagSnapshot(DEFS, o)).containsOnlyKeys("plat.oversize");
        assertThat(LineAttrs.attrSnapshot(DEFS, o, Map.of("plat.packing_slip", "GIFT")))
                .containsEntry("plat.packing_slip", "GIFT");
        assertThat(LineAttrs.attrSnapshot(DEFS, o, Map.of())).containsEntry("plat.packing_slip", "STANDARD");
    }

    @Test
    void stageAndBuyerVisibilityFollowTheDefinition() {
        Map<String, String> tags = Map.of("plat.oversize", "");
        Map<String, String> attrs = Map.of("plat.packing_slip", "GIFT");
        assertThat(LineAttrs.forStage(DEFS, tags, attrs, LineAttrs.FULFILLMENT))
                .containsOnlyKeys("plat.oversize", "plat.packing_slip");
        assertThat(LineAttrs.forStage(DEFS, tags, attrs, LineAttrs.AFTERSALE)).containsOnlyKeys("plat.packing_slip");
        assertThat(LineAttrs.buyerVisible(DEFS, Map.of("plat.packing_slip", "GIFT", "plat.old", "x")))
                .containsOnlyKeys("plat.packing_slip");
    }

    private static SplitPlanner.SplitLine line(String key, String tag) {
        return new SplitPlanner.SplitLine(
                key,
                ItemType.GOODS,
                null,
                1L,
                FulfillmentType.PHYSICAL,
                DeliveryBy.PLATFORM,
                9L,
                "90001",
                "CA",
                false,
                tag);
    }

    @Test
    void oversizeSplitsIntoItsOwnGroupAndOrdinaryKeyIsUnchanged() {
        List<SplitGroup> plain = SplitPlanner.split(List.of(line("a", null), line("b", null)), Map.of(), 10);
        assertThat(plain).hasSize(1);
        List<SplitGroup> mixed = SplitPlanner.split(
                List.of(line("a", null), line("b", "plat.oversize"), line("c", "plat.oversize")), Map.of(), 10);
        assertThat(mixed).hasSize(2);
        // 普通行的 groupKey 不因功能上线而变（进行中的结算会话 CONFIRM / SUBMIT 比对不受影响）
        assertThat(mixed.getFirst().groupKey()).isEqualTo(plain.getFirst().groupKey());
    }

    @Test
    void splitTagReadsTheOfferTags() {
        assertThat(LineAttrs.splitTag(OVERSIZE, offer(List.of(), Map.of("plat.oversize", ""), Map.of())))
                .isEqualTo("plat.oversize");
        assertThat(LineAttrs.splitTag(OVERSIZE, offer(List.of(), Map.of(), Map.of())))
                .isNull();
        assertThat(LineAttrs.splitTag(OVERSIZE, null)).isNull();
    }
}
