package com.yuanyuan.trade.application.address;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.application.tax.GroupTaxes;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 改地址纯函数规则与试算的税额汇总（review 拆分出 AddressChangeRules / AddressChangePlanner 后补充）。 */
class AddressChangeRulesTest {

    static ReceiverSnapshot receiver(String country) {
        return new ReceiverSnapshot(
                "A",
                "1",
                "a@example.test",
                "1 Main",
                null,
                "Portland",
                "OR",
                "97201",
                country,
                true,
                false,
                false,
                true,
                "h");
    }

    static ReceiverSnapshot cn(String zip, String regionCode) {
        return new ReceiverSnapshot(
                "张三",
                "13900000000",
                null,
                "文三路 90 号",
                null,
                "杭州市",
                "浙江省",
                zip,
                "CN",
                true,
                false,
                false,
                true,
                "h",
                "西湖区",
                regionCode);
    }

    @Test
    void chinaAddressesNeedARegionCodeButNotAPostcode() {
        assertThat(AddressChangeRules.deliverableShape(cn(null, "330106"))).isTrue();
        assertThat(AddressChangeRules.deliverableShape(cn("310000", null))).isFalse();
        assertThat(AddressChangeRules.deliverableShape(receiver("US"))).isTrue();
        ReceiverSnapshot noZip = new ReceiverSnapshot(
                "A", "1", null, "1 Main", null, "Portland", "OR", null, "US", true, false, false, true, "h");
        assertThat(AddressChangeRules.deliverableShape(noZip)).isFalse();
    }

    @Test
    void requestKeysAreStoredAsIsOrHashedAndRiskIdsAreDeterministic() {
        assertThat(AddressChangeRules.requestKey("B:abc")).isEqualTo("B:abc");
        String longKey = "B:" + "x".repeat(100);
        assertThat(AddressChangeRules.requestKey(longKey)).startsWith("H:").hasSize(66);
        assertThat(AddressChangeRules.requestKey(longKey)).isEqualTo(AddressChangeRules.requestKey(longKey));
        assertThat(AddressChangeRules.riskRequestId("B:abc"))
                .startsWith("addr:")
                .isEqualTo(AddressChangeRules.riskRequestId("B:abc"))
                .isNotEqualTo(AddressChangeRules.riskRequestId("B:abd"));
    }

    @Test
    void planReasonsMapToErrorCodes() {
        assertThat(code("LIMIT_REACHED")).isEqualTo(TradeError.TRADE_ADDRESS_CHANGE_LIMIT.name());
        assertThat(code("FEE_INCREASED")).isEqualTo(TradeError.TRADE_ADDRESS_FEE_INCREASED.name());
        assertThat(code("UNDELIVERABLE")).isEqualTo(TradeError.TRADE_ADDRESS_UNDELIVERABLE.name());
        assertThat(code("OUTBOUND")).isEqualTo(TradeError.TRADE_ADDRESS_LOCKED.name());
        assertThat(code("DISPUTE_HOLD")).isEqualTo(TradeError.TRADE_DISPUTE_HOLD.name());
        assertThat(code("NOT_MODIFIABLE")).isEqualTo(TradeError.TRADE_ACTION_NOT_ALLOWED.name());
        assertThat(AddressChangeRules.failure("VERSION_MISMATCH").code())
                .isEqualTo(TradeError.TRADE_ADDRESS_VERSION_CONFLICT.name());
        assertThat(AddressChangeRules.failure("UNDELIVERABLE").code())
                .isEqualTo(TradeError.TRADE_ADDRESS_UNDELIVERABLE.name());
        assertThat(AddressChangeRules.failure(null).code()).isEqualTo(TradeError.TRADE_ADDRESS_LOCKED.name());
    }

    @Test
    void limitReachedMessageFollowsTheConfiguredMaximum() {
        // review 修复：执行侧（changeAddress 试算拒绝）与展示侧（可执行操作的不可用原因）同一文案，随 trade.address-change.max
        var plan = new AddressChangePlanner.Plan(
                false, "LIMIT_REACHED", Map.of("max", 3), java.util.List.of(), BigDecimal.ZERO, null, Map.of(), 1, 0);
        BizException e = AddressChangeRules.rejection(plan);
        assertThat(e.code()).isEqualTo(TradeError.TRADE_ADDRESS_CHANGE_LIMIT.name());
        assertThat(e.getMessage()).isEqualTo("The shipping address can only be changed 3 times per order.");
        assertThat(AddressChangeRules.rejection(AddressChangePlanner.reject("LIMIT_REACHED", 1, 0))
                        .getMessage())
                .isEqualTo(TradeError.TRADE_ADDRESS_CHANGE_LIMIT.defaultMessage());
    }

    static String code(String reason) {
        BizException e = AddressChangeRules.rejection(AddressChangePlanner.reject(reason, 1, 1));
        return e.code();
    }

    @Test
    void addressConversionsDefaultTheCountry() {
        assertThat(AddressChangeRules.taxAddress(receiver(null)).country()).isEqualTo("US");
        assertThat(AddressChangeRules.taxAddress(receiver("CA")).country()).isEqualTo("CA");
        assertThat(AddressChangeRules.address(null)).isNull();
        assertThat(AddressChangeRules.address(receiver("US")).zip()).isEqualTo("97201");
    }

    @Test
    void groupTaxIsFreightTaxPlusLineTaxAndFeesAreSummed() {
        assertThat(GroupTaxes.tax(null)).isEqualByComparingTo("0");
        assertThat(GroupTaxes.fee(null)).isEqualByComparingTo("0");
        TaxProvider.GroupTax g = new TaxProvider.GroupTax(
                "S1",
                "calc",
                Map.of("L1", Money.usd(new BigDecimal("1.10")), "L2", Money.usd(new BigDecimal("0.40"))),
                Money.usd(new BigDecimal("0.25")),
                Map.of("CO_RDF", Money.usd(new BigDecimal("0.28"))),
                false,
                null);
        assertThat(GroupTaxes.tax(g)).isEqualByComparingTo("1.75");
        assertThat(GroupTaxes.fee(g)).isEqualByComparingTo("0.28");
        TaxProvider.GroupTax bare = new TaxProvider.GroupTax("S1", "calc", null, null, null, true, null);
        assertThat(GroupTaxes.tax(bare)).isEqualByComparingTo("0");
        assertThat(GroupTaxes.fee(bare)).isEqualByComparingTo("0");
    }
}
