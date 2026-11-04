package com.yuanyuan.trade.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.model.ServiceType;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.SplitGroup;
import com.yuanyuan.product.api.OfferServiceView;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 可选服务的勾选规则与送装一体的拆单维度（迭代 6 切片 6A）。 */
class ServiceSelectionTest {

    static OfferServiceView svc(long id, ServiceType kind, String mode, String group, boolean needsOnSite) {
        return new OfferServiceView(
                id,
                id,
                kind,
                mode,
                "INCLUDED".equals(mode),
                "s" + id,
                group,
                needsOnSite,
                Set.of(),
                null,
                List.of(),
                List.of());
    }

    final List<OfferServiceView> bound = List.of(
            svc(1, ServiceType.DELIVERY_INSTALL, "OPTIONAL", "INSTALL", false),
            svc(2, ServiceType.INSTALL, "OPTIONAL", "INSTALL", false),
            svc(3, ServiceType.HAUL_AWAY, "OPTIONAL", null, true));

    @Test
    void sameExclusiveGroupKeepsOnlyTheLatest() {
        assertThat(ServiceSelection.toggle(bound, List.of(1L), 2, true)).containsExactly(2L);
    }

    @Test
    void haulAwayNeedsAnOnSiteService() {
        assertThat(ServiceSelection.toggle(bound, List.of(), 3, true)).isNull();
        assertThat(ServiceSelection.toggle(bound, List.of(2L), 3, true)).containsExactly(2L, 3L);
    }

    @Test
    void removingTheOnSiteServiceDropsTheDependentOne() {
        assertThat(ServiceSelection.toggle(bound, List.of(2L, 3L), 2, false)).isEmpty();
    }

    @Test
    void includedOnSiteSatisfiesTheDependency() {
        List<OfferServiceView> withIncluded = List.of(
                svc(2, ServiceType.INSTALL, "INCLUDED", null, false),
                svc(3, ServiceType.HAUL_AWAY, "OPTIONAL", null, true));
        assertThat(ServiceSelection.toggle(withIncluded, List.of(), 3, true)).containsExactly(3L);
    }

    @Test
    void normalizeDropsUnknownIncludedAndUnmetDependencies() {
        assertThat(ServiceSelection.normalize(bound, List.of(9L, 3L))).isEmpty();
        assertThat(ServiceSelection.normalize(bound, List.of(1L, 2L, 3L))).containsExactly(2L, 3L);
    }

    @Test
    void providerDeliveryIsASeparateGroupButOrdinaryKeysDoNotChange() {
        SplitPlanner.SplitLine plain = new SplitPlanner.SplitLine(
                "a", ItemType.GOODS, null, 1, FulfillmentType.PHYSICAL, DeliveryBy.PLATFORM, 7L, "94607", "CA");
        SplitPlanner.SplitLine provider = new SplitPlanner.SplitLine(
                "b", ItemType.GOODS, null, 1, FulfillmentType.PHYSICAL, DeliveryBy.PLATFORM, 7L, "94607", "CA", true);
        SplitPlanner.SplitLine service = new SplitPlanner.SplitLine(
                "b:1", ItemType.SERVICE, "b", 1, FulfillmentType.SERVICE_APPOINTMENT, null, null, null, null);
        List<SplitGroup> groups = SplitPlanner.split(List.of(plain, provider, service), Map.of(), 10);
        assertThat(groups).hasSize(2);
        SplitGroup g = groups.stream()
                .filter(x -> x.lineKeys().contains("b"))
                .findFirst()
                .orElseThrow();
        // 服务行跟随主行，不因 SERVICE_APPOINTMENT 单独成组
        assertThat(g.lineKeys()).containsExactly("b", "b:1");
        // 普通行的分组键与加入 SHIP_MODE 维度之前一致（旧会话的配送方式不丢）
        List<SplitGroup> alone = SplitPlanner.split(List.of(plain), Map.of(), 10);
        assertThat(alone.getFirst().groupKey())
                .isEqualTo(groups.stream()
                        .filter(x -> x.lineKeys().contains("a"))
                        .findFirst()
                        .orElseThrow()
                        .groupKey());
    }
}
