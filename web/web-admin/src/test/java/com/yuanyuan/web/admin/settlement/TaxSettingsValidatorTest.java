package com.yuanyuan.web.admin.settlement;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TaxSettingsValidatorTest {

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "tax.registered-states|[]",
                "tax.registered-states|[{\"state\":\"NJ\",\"effectiveDate\":\"2027-01-04\"}]",
                "tax.fallback.state-rates|{\"CA\":\"7.25\",\"OR\":\"0\"}",
                "tax.regulatory-fee.rules|[{\"code\":\"CO_RDF\",\"state\":\"CO\",\"amount\":\"0.28\",\"scope\":\"ORDER\"}]",
                "tax.nexus.thresholds|{\"defaultSales\":\"100000\",\"defaultOrders\":200,\"states\":{\"CA\":{\"sales\":\"500000\"}}}",
                "tax.fallback.freight-taxable-states|NY, TX",
                "tax.fallback.enabled|true",
                "tax.cn-inclusive.rates|1090511010000000000=0.13,SHIPPING=0.09",
                "tax.cn-inclusive.rates|''",
            })
    void accepts(String key, String value) {
        assertThatCode(() -> TaxSettingsValidator.validate(key, value)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "tax.registered-states|{}",
                "tax.registered-states|[{\"state\":\"nj\",\"effectiveDate\":\"2027-01-04\"}]",
                "tax.registered-states|[{\"state\":\"NJ\",\"effectiveDate\":\"soon\"}]",
                "tax.registered-states|[{\"state\":\"NJ\",\"effectiveDate\":\"2027-01-04\"},{\"state\":\"NJ\",\"effectiveDate\":\"2027-02-04\"}]",
                "tax.fallback.state-rates|{\"CA\":\"26\"}",
                "tax.fallback.state-rates|{\"CA\":\"-1\"}",
                "tax.fallback.state-rates|{\"California\":\"7\"}",
                "tax.fallback.state-rates|not json",
                "tax.regulatory-fee.rules|[{\"state\":\"CO\",\"amount\":\"0.28\"}]",
                "tax.regulatory-fee.rules|[{\"code\":\"X\",\"state\":\"CO\",\"amount\":\"abc\"}]",
                "tax.regulatory-fee.rules|[{\"code\":\"X\",\"state\":\"CO\",\"amount\":\"1\",\"scope\":\"LINE\"}]",
                "tax.nexus.thresholds|{\"nearRatio\":\"0.8\"}",
                "tax.nexus.thresholds|{\"defaultSales\":\"1\",\"nearRatio\":\"2\"}",
                "tax.fallback.freight-taxable-states|New York",
                "tax.cn-inclusive.rates|=0.13",
                "tax.cn-inclusive.rates|1090511010000000000=0.3",
                "tax.cn-inclusive.rates|SHIPPING=abc",
                "tax.cn-inclusive.rates|SHIPPING",
            })
    void rejects(String key, String value) {
        assertThatThrownBy(() -> TaxSettingsValidator.validate(key, value)).isInstanceOf(BizException.class);
    }
}
