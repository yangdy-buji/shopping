package com.yuanyuan.web.admin.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.cs.api.CaseChannel;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CaseSummaryView;
import com.yuanyuan.cs.api.CaseType;
import com.yuanyuan.cs.api.OpsCaseApi;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.fulfillment.api.Direction;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PackageView;
import com.yuanyuan.payment.api.PaymentAdminApi.DisputeDetailView;
import com.yuanyuan.payment.api.PaymentAdminApi.DisputeView;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.trade.api.LineView;
import com.yuanyuan.trade.api.OpsOrderApi;
import com.yuanyuan.trade.api.OrderDetailView;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.PriceBreakdownView;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.api.SellerOrderRowView;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 拒付举证材料汇总（变更 iteration-4 #134）。 */
class DisputeEvidenceAssemblerTest {

    static final Instant NOW = Instant.parse("2026-12-10T18:00:00Z");

    static DisputeDetailView dispute(Map<String, String> draft) {
        DisputeView v = new DisputeView(
                "DP1",
                "PAY1",
                "T1",
                "P1",
                Money.usd("57.49"),
                "product_not_received",
                "OPEN",
                "needs_response",
                NOW.plusSeconds(86400 * 5),
                false,
                null,
                false,
                null,
                NOW,
                null);
        return new DisputeDetailView(v, draft, Map.of("card", "visa ****4242"), null, null, null, List.of());
    }

    static OrderDetailView order(String no) {
        ReceiverSnapshot r = new ReceiverSnapshot(
                "Jane Doe",
                "+14155550123",
                "jane@example.test",
                "1 Main St",
                "Apt 2",
                "Springfield",
                "CA",
                "94105-1234",
                "US",
                true,
                false,
                false,
                true,
                "h");
        LineView line = new LineView(
                11L,
                ItemType.GOODS,
                null,
                5L,
                6L,
                "Desk Lamp",
                null,
                List.of(),
                Money.usd("25.00"),
                new Quantity(new BigDecimal("2")),
                Money.usd("50.00"),
                Money.usd("0"),
                Money.usd("50.00"),
                null,
                Map.of(),
                null);
        return new OrderDetailView(
                no,
                "P1",
                1,
                OrderStatus.SHIPPED,
                "Shipped",
                null,
                List.of(),
                r,
                List.of(line),
                new PriceBreakdownView(null, null, null, null, null, null, null, Money.usd("57.49"), null),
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

    static PackageView pkg(Direction dir, String zip) {
        return new PackageView(
                "PK1",
                dir,
                "D1",
                "USPS",
                "GROUND",
                "9400111",
                null,
                null,
                "Delivered, front door",
                NOW,
                NOW,
                NOW.plusSeconds(3600),
                zip,
                true,
                true,
                true,
                List.of());
    }

    static CaseSummaryView kase() {
        return new CaseSummaryView(
                "CS1",
                CaseType.INQUIRY,
                "OTHER",
                "Where is my order",
                CaseStatus.RESOLVED,
                Priority.P3,
                CaseChannel.WEB,
                "S1",
                null,
                null,
                null,
                null,
                NOW);
    }

    @Test
    void buildsStripeFieldsWithoutPhone() {
        DisputeEvidenceAssembler.Assembled a = DisputeEvidenceAssembler.build(
                dispute(Map.of()),
                List.of(order("S1")),
                Map.of("S1", List.of(pkg(Direction.OUTBOUND, "94105"), pkg(Direction.RETURN, "94105"))),
                List.of(kase()),
                "https://shop.example/policies/returns",
                List.of());
        Map<String, String> f = a.fields();
        assertThat(f.get("product_description")).isEqualTo("2 x Desk Lamp (50.00)");
        assertThat(f.get("customer_name")).isEqualTo("Jane Doe");
        assertThat(f.get("customer_email_address")).isEqualTo("jane@example.test");
        assertThat(f.get("shipping_address")).isEqualTo("1 Main St, Apt 2, Springfield, CA 94105-1234, US");
        assertThat(f.get("shipping_carrier")).isEqualTo("USPS");
        assertThat(f.get("shipping_tracking_number")).isEqualTo("9400111");
        assertThat(f.get("shipping_date")).isEqualTo("2026-12-10");
        assertThat(f.get("refund_policy_disclosure")).contains("https://shop.example/policies/returns");
        String text = f.get("uncategorized_text");
        assertThat(text)
                .contains("Order P1, disputed amount 57.49 USD")
                .contains("card visa ****4242")
                .contains("delivery ZIP 94105 matches the shipping address")
                .contains("signature obtained")
                .contains("carrier delivery photo available")
                .contains("CS1 [INQUIRY, RESOLVED] Where is my order");
        assertThat(String.join("|", f.values())).doesNotContain("4155550123");
        // 所有字段都在渠道白名单内
        assertThat(f.keySet())
                .allMatch(k -> List.of(
                                "product_description",
                                "customer_name",
                                "customer_email_address",
                                "shipping_address",
                                "shipping_carrier",
                                "shipping_tracking_number",
                                "shipping_date",
                                "refund_policy_disclosure",
                                "uncategorized_text")
                        .contains(k));
        assertThat(a.unavailable()).containsExactly("customer_purchase_ip", "billing_address");
    }

    @Test
    void unshippedOrderAndMissingSources() {
        DisputeEvidenceAssembler.Assembled a = DisputeEvidenceAssembler.build(
                dispute(Map.of()), List.of(order("S1")), Map.of("S1", List.of()), List.of(), null, List.of("support"));
        assertThat(a.fields()).doesNotContainKeys("shipping_carrier", "shipping_tracking_number", "shipping_date");
        assertThat(a.fields().get("uncategorized_text"))
                .contains("No package has left the warehouse")
                .contains("No customer service contact");
        assertThat(a.fields().get("refund_policy_disclosure")).doesNotContain("http");
        assertThat(a.unavailable()).contains("support", "refund_policy_url", "customer_purchase_ip");

        DisputeEvidenceAssembler.Assembled none = DisputeEvidenceAssembler.build(
                dispute(Map.of()), List.of(), Map.of(), List.of(), null, List.of("order"));
        assertThat(none.unavailable()).contains("order", "shipping_address");
        assertThat(none.fields()).containsKey("uncategorized_text");
    }

    @Test
    void deliveryZipMismatchIsStated() {
        DisputeEvidenceAssembler.Assembled a = DisputeEvidenceAssembler.build(
                dispute(Map.of()),
                List.of(order("S1")),
                Map.of("S1", List.of(pkg(Direction.OUTBOUND, "10001"))),
                List.of(),
                null,
                List.of());
        assertThat(a.fields().get("uncategorized_text"))
                .contains("delivery ZIP 10001 differs from the shipping address");
    }

    /** 卡校验结果（变更 iteration-5 #805）随支付事实进入 uncategorized_text，原始码原样引用。 */
    @Test
    void cardChecksFromPaymentFactsAreQuotedInTheText() {
        DisputeDetailView base = dispute(Map.of());
        Map<String, String> facts = new java.util.LinkedHashMap<>(base.paymentFacts());
        facts.put("avsCheck", "MATCH");
        facts.put("avsRaw", "line1=pass;postal=pass");
        facts.put("cvcCheck", "MATCH");
        facts.put("threeDSecure", "AUTHENTICATED");
        facts.put("threeDSecureLiabilityShift", "true");
        DisputeDetailView d =
                new DisputeDetailView(base.dispute(), base.evidenceDraft(), facts, null, null, null, List.of());
        String text = DisputeEvidenceAssembler.build(d, List.of(), Map.of(), List.of(), null, List.of())
                .fields()
                .get("uncategorized_text");
        assertThat(text)
                .contains("avsCheck MATCH")
                .contains("avsRaw line1=pass;postal=pass")
                .contains("cvcCheck MATCH")
                .contains("threeDSecure AUTHENTICATED")
                .contains("threeDSecureLiabilityShift true");
    }

    @Test
    void mergeKeepsOperatorEditsUnlessOverwrite() {
        Map<String, String> current = Map.of("uncategorized_text", "operator note", "product_description", " ");
        Map<String, String> assembled = Map.of("uncategorized_text", "auto", "product_description", "2 x Lamp");
        var kept = DisputeEvidenceAssembler.merge(current, assembled, false);
        assertThat(kept.getKey()).containsEntry("uncategorized_text", "operator note");
        assertThat(kept.getKey()).containsEntry("product_description", "2 x Lamp");
        assertThat(kept.getValue()).containsExactly("product_description");
        var over = DisputeEvidenceAssembler.merge(current, assembled, true);
        assertThat(over.getKey()).containsEntry("uncategorized_text", "auto");
        assertThat(DisputeEvidenceAssembler.merge(null, assembled, false).getValue())
                .hasSize(2);
    }

    @Test
    void assembleCallsSourcesAndDegradesPerSource() {
        OpsOrderApi orders = mock(OpsOrderApi.class);
        FulfillmentApi fulfillment = mock(FulfillmentApi.class);
        OpsCaseApi cases = mock(OpsCaseApi.class);
        FeatureFlags flags = mock(FeatureFlags.class);
        SellerOrderRowView row = mock(SellerOrderRowView.class);
        when(row.orderNo()).thenReturn("S1");
        when(orders.search(any())).thenReturn(new PageResult<>(List.of(row), 1, 1, 50));
        when(orders.detail("S1")).thenReturn(order("S1"));
        when(fulfillment.listPackages("S1")).thenThrow(new IllegalStateException("down"));
        when(cases.queue(any())).thenReturn(new PageResult<>(List.of(kase()), 1, 1, 20));
        when(flags.isOn(anyString(), any())).thenReturn(true);
        DisputeEvidenceAssembler assembler =
                new DisputeEvidenceAssembler(orders, fulfillment, cases, flags, "https://shop.example/");
        DisputeEvidenceAssembler.Assembled a = assembler.assemble(dispute(Map.of()));
        assertThat(a.unavailable()).contains("shipping");
        assertThat(a.fields().get("refund_policy_disclosure")).contains("https://shop.example/policies/returns");
        assertThat(a.fields().get("uncategorized_text")).contains("CS1");

        when(orders.search(any())).thenThrow(new IllegalStateException("down"));
        when(flags.isOn(anyString(), any())).thenThrow(new IllegalStateException("down"));
        DisputeEvidenceAssembler.Assembled b = assembler.assemble(dispute(Map.of()));
        assertThat(b.unavailable()).contains("order", "refund_policy_url");
    }
}
