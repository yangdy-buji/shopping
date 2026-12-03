// 规则 money-explicit-currency 的反例 / 正例 fixture（semgrep --test .semgrep/）。不参与编译，CI 主扫描排除本目录。
package fixture.semgrep;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import java.math.BigDecimal;

class MoneyExplicitCurrencyFixture {

    Money usdString() {
        // ruleid: money-explicit-currency
        return Money.usd("1.00");
    }

    Money usdDecimal(BigDecimal amount) {
        // ruleid: money-explicit-currency
        return Money.usd(amount);
    }

    Money zero() {
        // ruleid: money-explicit-currency
        return Money.zero();
    }

    Money qualified() {
        // ruleid: money-explicit-currency
        return com.yuanyuan.common.Money.zero();
    }

    Money methodReference(java.util.Optional<String> v) {
        // ruleid: money-explicit-currency
        return v.map(Money::usd).orElse(null);
    }

    Money siteCurrency(BigDecimal amount) {
        // ok: money-explicit-currency
        return Money.of(amount, SiteContext.currency());
    }

    Money siteZero() {
        // ok: money-explicit-currency
        return Money.zero(SiteContext.currency());
    }

    Money sameCurrencyAs(Money other) {
        // ok: money-explicit-currency
        return Money.zero(other.currency());
    }
}
