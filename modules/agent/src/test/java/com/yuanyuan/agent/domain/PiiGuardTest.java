package com.yuanyuan.agent.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.agent.api.PiiMode;
import com.yuanyuan.agent.domain.PiiGuard.Kind;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PiiGuardTest {

    static Optional<Kind> kind(String key, String value) {
        return PiiGuard.check(Map.of(key, value)).map(PiiGuard.Finding::kind);
    }

    @Test
    void namesAreBlockedByVariableName() {
        assertThat(kind("buyerName", "Jane Doe")).contains(Kind.NAME);
        assertThat(kind("first_name", "Jane")).contains(Kind.NAME);
        assertThat(kind("recipient", "J. Doe")).contains(Kind.NAME);
        assertThat(kind("assigneeName", "Bob")).contains(Kind.NAME);
        // 非个人的名称放行
        assertThat(kind("productName", "Oak Desk")).isEmpty();
        assertThat(kind("warehouseName", "Ontario DC")).isEmpty();
        assertThat(kind("skuName", "Blue / L")).isEmpty();
        // 空值不算
        assertThat(kind("buyerName", "")).isEmpty();
    }

    @Test
    void emailsAreBlockedByNameOrValue() {
        assertThat(kind("email", "x")).contains(Kind.EMAIL);
        assertThat(kind("ticketText", "contact me at jane.doe@example.com please"))
                .contains(Kind.EMAIL);
    }

    @Test
    void phonesAreBlockedButInternalNumbersPass() {
        assertThat(kind("phone", "x")).contains(Kind.PHONE);
        assertThat(kind("note", "call (415) 555-0123")).contains(Kind.PHONE);
        assertThat(kind("note", "+1 415.555.0123")).contains(Kind.PHONE);
        assertThat(kind("orderNo", "4155550123")).isEmpty();
        assertThat(kind("offerId", "1234567890")).isEmpty();
        assertThat(kind("orderIds", "4155550123, 4155550124")).isEmpty();
        // 键名不是 id / no 时同样的 10 位数字按电话拦
        assertThat(kind("note", "ref 4155550123")).contains(Kind.PHONE);
    }

    @Test
    void addressesAreBlockedByNameOrValue() {
        assertThat(kind("shippingAddress", "x")).contains(Kind.ADDRESS);
        assertThat(kind("line1", "x")).contains(Kind.ADDRESS);
        assertThat(kind("note", "ship to 1600 Amphitheatre Pkwy")).contains(Kind.ADDRESS);
        assertThat(kind("note", "1 Main St, Denver")).contains(Kind.ADDRESS);
        assertThat(kind("note", "PO Box 123")).contains(Kind.ADDRESS);
        // 州与邮编前 3 位放行；完整邮编按键名拦
        assertThat(kind("state", "CO")).isEmpty();
        assertThat(kind("zip3", "802")).isEmpty();
        assertThat(kind("zip", "802")).isEmpty();
        assertThat(kind("zip", "80202")).contains(Kind.ADDRESS);
        assertThat(kind("note", "3 items in 2 boxes")).isEmpty();
    }

    @Test
    void cardsAreBlocked() {
        assertThat(kind("note", "card 4242 4242 4242 4242")).contains(Kind.CARD);
        assertThat(kind("paymentRef", "4000002500003155")).contains(Kind.CARD);
    }

    @Test
    void ordinaryBusinessDataPasses() {
        assertThat(PiiGuard.check(Map.of(
                        "orderNo", "202611180001",
                        "status", "SHIPPED",
                        "amount", "74.28 USD",
                        "state", "CA",
                        "category", "Furniture",
                        "summary", "Buyer asks when the desk ships; carrier shows label created 3 days ago.")))
                .isEmpty();
    }

    @Test
    void findingCarriesOnlyTheVariableName() {
        PiiGuard.Finding f = PiiGuard.check(Map.of("note", "jane@example.com")).orElseThrow();
        assertThat(f.variable()).isEqualTo("note");
        assertThat(f.toString()).doesNotContain("jane");
    }

    static Optional<Kind> conversation(String key, String value) {
        return PiiGuard.check(Map.of(key, value), PiiMode.CONVERSATION, Set.of())
                .map(PiiGuard.Finding::kind);
    }

    @Test
    void conversationModeSkipsStreetAndNameRulesButKeepsContactAndCards() {
        String quantity = "500 totes to place an order";
        assertThat(kind("note", quantity)).contains(Kind.ADDRESS);
        assertThat(conversation("note", quantity)).isEmpty();
        assertThat(conversation("note", "PO Box 123")).isEmpty();
        assertThat(conversation("buyerName", "Jane Doe")).isEmpty();
        assertThat(conversation("shippingAddress", "x")).isEmpty();
        assertThat(conversation("note", "mail jane@example.com")).contains(Kind.EMAIL);
        assertThat(conversation("email", "x")).contains(Kind.EMAIL);
        assertThat(conversation("note", "call (415) 555-0123")).contains(Kind.PHONE);
        assertThat(conversation("note", "card 4242 4242 4242 4242")).contains(Kind.CARD);
        assertThat(conversation("orderNo", "4155550123")).isEmpty();
    }

    @Test
    void publicVariablesAreSkipped() {
        Map<String, String> vars = Map.of("kb", "mail sales@example.com", "note", "hello");
        assertThat(PiiGuard.check(vars, PiiMode.CONVERSATION, Set.of("kb"))).isEmpty();
        assertThat(PiiGuard.check(vars, PiiMode.CONVERSATION, Set.of()).map(PiiGuard.Finding::variable))
                .contains("kb");
    }

    @Test
    void conversationPhonesNeedCountryCodeOrFormatting() {
        for (String blocked : new String[] {
            "+86 138 0013 8000", "+8613800138000", "+44 20 7946 0958", "(415) 555-0132", "415-555-0132"
        }) {
            assertThat(conversation("note", "reach me at " + blocked))
                    .as(blocked)
                    .contains(Kind.PHONE);
        }
        for (String ok : new String[] {"HS 4202921500", "5000 pcs", "500 totes to place an order"}) {
            assertThat(conversation("note", ok)).as(ok).isEmpty();
        }
        // STRICT 不变：连续 10 位仍按电话拦
        assertThat(kind("note", "HS 4202921500")).contains(Kind.PHONE);
    }
}
