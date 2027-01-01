package com.yuanyuan.web.admin.cs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.aftersale.api.AftersaleQueryApi;
import com.yuanyuan.aftersale.api.AftersaleSummaryView;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.cs.api.CaseChannel;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CaseSummaryView;
import com.yuanyuan.cs.api.CaseType;
import com.yuanyuan.cs.api.CompensationBearer;
import com.yuanyuan.cs.api.CompensationSource;
import com.yuanyuan.cs.api.CompensationStatus;
import com.yuanyuan.cs.api.CompensationType;
import com.yuanyuan.cs.api.CompensationView;
import com.yuanyuan.cs.api.CsSidebarApi.SidebarContextView;
import com.yuanyuan.cs.api.OpsCaseApi;
import com.yuanyuan.cs.api.PayoutMethod;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.trade.api.OpsOrderApi;
import com.yuanyuan.trade.api.OrderDetailView;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.PriceBreakdownView;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.user.api.BuyerApi;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsSidebar;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 侧栏聚合：个人信息脱敏（姓名、电话掩码、无街道、邮编前 3 位、邮箱掩码），分区失败只标 unavailable。 */
class CsSidebarAssemblerTest {

    static final Instant NOW = Instant.parse("2026-12-10T18:00:00Z");

    OpsOrderApi orders = mock(OpsOrderApi.class);
    FulfillmentApi fulfillment = mock(FulfillmentApi.class);
    AftersaleQueryApi aftersales = mock(AftersaleQueryApi.class);
    OpsCaseApi cases = mock(OpsCaseApi.class);
    BuyerApi buyers = mock(BuyerApi.class);
    CsSidebarAssembler assembler = new CsSidebarAssembler(orders, fulfillment, aftersales, cases, buyers);

    static OrderDetailView order(String no) {
        ReceiverSnapshot r = new ReceiverSnapshot(
                "Jane Doe",
                "+14155550123",
                "jane@example.test",
                "1 Main St",
                "Apt 2",
                "Springfield",
                "CA",
                "94105",
                "US",
                true,
                false,
                false,
                true,
                "h");
        PriceBreakdownView p =
                new PriceBreakdownView(null, null, null, null, null, null, null, Money.usd("25.00"), null);
        return new OrderDetailView(
                no,
                "P" + no,
                1,
                OrderStatus.SHIPPED,
                "Shipped",
                null,
                List.of(),
                r,
                List.of(),
                p,
                List.of(),
                "Visa 4242",
                null,
                NOW,
                NOW,
                null,
                List.of(),
                Map.of(),
                Money.zero(),
                false,
                false,
                "self.vsmall.2c",
                1,
                null,
                null,
                false);
    }

    static CaseSummaryView summary() {
        return new CaseSummaryView(
                "CS1",
                CaseType.INQUIRY,
                "OTHER",
                "Help",
                CaseStatus.ASSIGNED,
                Priority.P3,
                CaseChannel.WEB,
                "S1",
                null,
                5L,
                null,
                null,
                NOW);
    }

    @Test
    void masksPersonalDataAndAggregatesSections() throws Exception {
        when(orders.detail("S1")).thenReturn(order("S1"));
        when(fulfillment.listPackages("S1"))
                .thenReturn(List.of(new FulfillmentApi.PackageView(
                        "PK1",
                        null,
                        "S1",
                        "USPS",
                        "GROUND",
                        "9400",
                        null,
                        null,
                        "Delivered",
                        NOW,
                        NOW,
                        NOW,
                        "94105",
                        false,
                        true,
                        true,
                        List.of())));
        when(aftersales.listByOrder("S1"))
                .thenReturn(List.of(new AftersaleSummaryView(
                        "AS1",
                        "S1",
                        null,
                        null,
                        null,
                        "DAMAGED",
                        Money.usd("5.00"),
                        Money.usd("0.00"),
                        null,
                        "Mug",
                        NOW,
                        null,
                        true,
                        null)));
        when(aftersales.find("AS2")).thenReturn(Optional.empty());
        when(buyers.getBuyer(42L)).thenReturn(new BuyerApi.BuyerView(42L, "jane@example.test", "Jane", "ACTIVE"));
        when(cases.listCompensations(any()))
                .thenReturn(PageResult.of(
                        List.of(new CompensationView(
                                "CP1",
                                CompensationSource.GOODWILL,
                                "r",
                                CompensationType.GOODWILL,
                                CompensationBearer.PLATFORM,
                                "CS1",
                                null,
                                "S1",
                                42,
                                Money.usd("10.00"),
                                PayoutMethod.COUPON,
                                CompensationStatus.PAID,
                                1,
                                5L,
                                5L,
                                null,
                                9L,
                                NOW,
                                NOW,
                                null)),
                        1,
                        new PageQuery(1, 10)));

        CsSidebar s = assembler.assemble(new SidebarContextView(summary(), 42L, "S1", "AS2", List.of("S1"), List.of()));

        assertThat(s.unavailable()).isEmpty();
        assertThat(s.buyerEmailMasked()).isNotEqualTo("jane@example.test").contains("***");
        assertThat(s.orders()).singleElement().satisfies(o -> {
            assertThat(o.receiverNameMasked()).isNotEqualTo("Jane Doe");
            assertThat(o.receiverPhoneMasked()).isNotEqualTo("+14155550123");
            assertThat(o.receiverZip3()).isEqualTo("941**");
            assertThat(o.payAmount().amount()).isEqualTo("25.00");
            assertThat(o.packages()).singleElement().satisfies(p -> {
                assertThat(p.deliveredZip3()).isEqualTo("941**");
                assertThat(p.signatureObtained()).isTrue();
            });
        });
        assertThat(s.aftersales())
                .extracting(CsAdminDtos.CsSidebarAftersale::aftersaleNo)
                .containsExactly("AS1");
        assertThat(s.compensations())
                .singleElement()
                .satisfies(c -> assertThat(c.couponId()).isEqualTo("9"));
        assertThat(s.caseSummary().caseNo()).isEqualTo("CS1");

        String json = JsonMapper.builder().build().writeValueAsString(s);
        assertThat(json)
                .doesNotContain("jane@example.test")
                .doesNotContain("Jane Doe")
                .doesNotContain("1 Main St")
                .doesNotContain("Springfield")
                .doesNotContain("4155550123")
                .doesNotContain("94105");
    }

    @Test
    void failingSectionsAreMarkedUnavailable() {
        when(orders.detail("S1")).thenReturn(order("S1"));
        when(fulfillment.listPackages("S1")).thenThrow(new UnsupportedOperationException("iteration 3 contract"));
        when(aftersales.listByOrder("S1")).thenThrow(new IllegalStateException("down"));
        when(orders.detail("S2")).thenThrow(new IllegalStateException("gone"));
        when(buyers.getBuyer(42L)).thenThrow(new IllegalStateException("x"));
        when(cases.listCompensations(any())).thenThrow(new IllegalStateException("x"));

        CsSidebar s = assembler.assemble(new SidebarContextView(null, 42L, null, null, List.of("S1", "S2"), List.of()));

        assertThat(s.unavailable()).containsExactly("BUYER", "PACKAGES", "AFTERSALES", "ORDERS", "COMPENSATIONS");
        assertThat(s.orders())
                .singleElement()
                .satisfies(o -> assertThat(o.packages()).isEmpty());
        assertThat(s.buyerEmailMasked()).isNull();
        assertThat(s.caseSummary()).isNull();
    }

    @Test
    void unidentifiedRequesterGetsNoOrders() {
        CsSidebar s = assembler.assemble(new SidebarContextView(null, null, null, null, List.of(), List.of()));
        assertThat(s.orders()).isEmpty();
        assertThat(s.buyerId()).isNull();
        assertThat(s.compensations()).isEmpty();
        assertThat(CsSidebarAssembler.zip3(null)).isNull();
        assertThat(CsSidebarAssembler.zip3("12")).isEqualTo("***");
    }
}
