package com.yuanyuan.trade.application.limit;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.trade.api.LimitScope;
import com.yuanyuan.trade.api.LimitWindow;
import com.yuanyuan.trade.api.PurchaseLimitApi.PurchaseLimitCommand;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 限购规则保存前校验：TRADE_LIMIT_RULE_INVALID 的变体 key，英文与迁移前一致（iteration-4 #290）。 */
class PurchaseLimitRuleTextTest {

    static PurchaseLimitCommand cmd(
            LimitScope scope, Quantity perOrder, Quantity perBuyer, LimitWindow window, Instant start, Instant end) {
        return new PurchaseLimitCommand(
                null, 1L, 9L, scope, 0L, perOrder, perBuyer, window, Set.of(), false, false, start, end, 0);
    }

    static void rejects(PurchaseLimitCommand c, String variant, String english) {
        assertThatThrownBy(() -> PurchaseLimitService.validate(c)).isInstanceOfSatisfying(BizException.class, e -> {
            org.assertj.core.api.Assertions.assertThat(e.code()).isEqualTo("TRADE_LIMIT_RULE_INVALID");
            org.assertj.core.api.Assertions.assertThat(e.messageKey()).isEqualTo("TRADE_LIMIT_RULE_INVALID." + variant);
            org.assertj.core.api.Assertions.assertThat(e.getMessage()).isEqualTo(english);
        });
    }

    @Test
    void invalidRulesAreRejectedWithKeys() {
        Instant t = Instant.parse("2026-12-01T00:00:00Z");
        rejects(cmd(null, Quantity.ONE, null, null, null, null), "scopeRequired", "Scope is required.");
        rejects(
                cmd(LimitScope.GLOBAL, null, null, null, null, null),
                "limitRequired",
                "Set a per-order or per-customer limit.");
        rejects(
                cmd(LimitScope.GLOBAL, new Quantity(new BigDecimal("1.5")), null, null, null, null),
                "wholeNumber",
                "Limits must be whole numbers greater than 0.");
        rejects(
                cmd(LimitScope.GLOBAL, null, Quantity.ONE, null, null, null),
                "windowRequired",
                "A per-customer limit needs a time window.");
        rejects(
                cmd(LimitScope.GLOBAL, null, Quantity.ONE, LimitWindow.ACTIVITY, t, null),
                "activityTimeRequired",
                "An activity limit needs a start and end time.");
        rejects(
                cmd(LimitScope.GLOBAL, Quantity.ONE, null, null, t, t),
                "timeRange",
                "End time must be after start time.");
        assertThatCode(() ->
                        PurchaseLimitService.validate(cmd(LimitScope.GLOBAL, Quantity.ONE, null, null, null, null)))
                .doesNotThrowAnyException();
    }
}
